package org.openmetadata.it.tests;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.awaitility.core.ConditionTimeoutException;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.job.api.Job;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.MlModelServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateAPICollection;
import org.openmetadata.schema.api.data.CreateAPIEndpoint;
import org.openmetadata.schema.api.data.CreateChart;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.api.data.CreateDashboardDataModel;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.data.CreateMlModel;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.UpdateColumn;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.api.services.CreateApiService;
import org.openmetadata.schema.api.services.CreateDashboardService;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.api.tasks.BulkTaskOperation;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.tasks.Payload;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.api.tests.CreateTestDefinition;
import org.openmetadata.schema.configuration.AssetCertificationSettings;
import org.openmetadata.schema.entity.Type;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.APICollection;
import org.openmetadata.schema.entity.data.APIEndpoint;
import org.openmetadata.schema.entity.data.Chart;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.MlModel;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.ApiService;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.MlModelService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.entity.type.CustomProperty;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Assignees__1.EmptyAssigneeStrategy;
import org.openmetadata.schema.services.connections.api.OpenAPISchemaURL;
import org.openmetadata.schema.services.connections.api.RestConnection;
import org.openmetadata.schema.services.connections.database.MysqlConnection;
import org.openmetadata.schema.services.connections.database.common.basicAuth;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestPlatform;
import org.openmetadata.schema.type.APIRequestMethod;
import org.openmetadata.schema.type.ApiConnection;
import org.openmetadata.schema.type.BulkTaskOperationParams;
import org.openmetadata.schema.type.BulkTaskOperationResult;
import org.openmetadata.schema.type.BulkTaskOperationType;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.MetadataCompletionPayload;
import org.openmetadata.schema.type.MetricType;
import org.openmetadata.schema.type.MetricUnitOfMeasurement;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolution;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.TestDefinitionEntityType;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ApiException;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.Workflow;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;
import org.openmetadata.service.governance.workflows.elements.triggers.PeriodicBatchEntityTrigger;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository.StopRequest;
import org.openmetadata.service.tasks.TaskResolutionScope;

// import org.openmetadata.schema.utils.MessageParser; // Use manual construction

/**
 * Integration tests for WorkflowDefinition entity operations.
 *
 * <p>Tests workflow definition CRUD operations using raw HTTP calls due to complex schema
 * dependencies.
 *
 * <p>Migrated from: org.openmetadata.service.resources.governance.WorkflowDefinitionResourceTest
 *
 * <p>Every workflow a test deploys either never runs on its own (a periodic batch that is never
 * scheduled, a no-op trigger) or has a trigger filter or batch query that admits only entities the
 * test created, and every workflow name is the test's own, so the class and its methods run next
 * to other tests. It holds the hook-workflow lock because
 * some tests deploy Enforce workflows, and the tableColumn custom-property lock because one test
 * adds a custom property to that type.
 */
@ResourceLock(
    value = SharedResourceLocks.GOVERNANCE_HOOK_WORKFLOWS,
    mode = ResourceAccessMode.READ_WRITE)
@ResourceLock(
    value = SharedResourceLocks.TABLE_COLUMN_CUSTOM_PROPERTIES,
    mode = ResourceAccessMode.READ_WRITE)
@ExtendWith(TestNamespaceExtension.class)
public class WorkflowDefinitionResourceIT extends BaseWorkflowDefinitionIT {

  // Inner class to hold test entities for each test
  private static class TestEntities {
    final DatabaseService databaseService;
    final Database database;
    final DatabaseSchema databaseSchema;
    final List<Table> testTables;

    TestEntities(DatabaseService service, Database db, DatabaseSchema schema, List<Table> tables) {
      this.databaseService = service;
      this.database = db;
      this.databaseSchema = schema;
      this.testTables = tables;
    }
  }

  @Test
  void test_listWorkflowDefinitions(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, BASE_PATH, null, RequestOptions.builder().build());

    assertNotNull(response);
    JsonNode root = MAPPER.readTree(response);
    assertTrue(root.has("data"));
  }

  @Test
  void test_createAndGetWorkflowDefinition(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> createRequest = buildMinimalWorkflowRequest(ns.prefix("testWorkflow"));
    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, createRequest, RequestOptions.builder().build());

    assertNotNull(createResponse);
    JsonNode created = MAPPER.readTree(createResponse);
    assertTrue(created.has("id"));
    assertTrue(created.has("name"));
    assertEquals(ns.prefix("testWorkflow"), created.get("name").asText());

    // Track the created workflow for cleanup
    trackWorkflowFromJson(created);

    String workflowId = created.get("id").asText();
    String getResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                BASE_PATH + "/" + workflowId,
                null,
                RequestOptions.builder().build());

    assertNotNull(getResponse);
    JsonNode fetched = MAPPER.readTree(getResponse);
    assertEquals(workflowId, fetched.get("id").asText());
  }

  @Test
  void test_getWorkflowDefinitionByName(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    String workflowName = ns.prefix("getByNameWorkflow");
    Map<String, Object> createRequest = buildMinimalWorkflowRequest(workflowName);
    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, createRequest, RequestOptions.builder().build());

    JsonNode created = MAPPER.readTree(createResponse);
    String workflowId = created.get("id").asText();

    // Track the created workflow for cleanup
    trackWorkflowFromJson(created);

    String getResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                BASE_PATH + "/name/" + workflowName,
                null,
                RequestOptions.builder().build());

    assertNotNull(getResponse);
    JsonNode fetched = MAPPER.readTree(getResponse);
    assertEquals(workflowId, fetched.get("id").asText());
    assertEquals(workflowName, fetched.get("name").asText());
  }

  @Test
  void test_updateWorkflowDefinition(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> createRequest = buildMinimalWorkflowRequest(ns.prefix("updateWorkflow"));
    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, createRequest, RequestOptions.builder().build());

    JsonNode created = MAPPER.readTree(createResponse);
    String workflowId = created.get("id").asText();

    Map<String, Object> updateRequest = new HashMap<>(createRequest);
    updateRequest.put("description", "Updated workflow description");
    String updateResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.PUT, BASE_PATH, updateRequest, RequestOptions.builder().build());

    assertNotNull(updateResponse);
    JsonNode updated = MAPPER.readTree(updateResponse);
    assertEquals("Updated workflow description", updated.get("description").asText());
  }

  /** A definition ID that still embeds its key would no longer reproduce #36148. */
  private static void assertFlowableGeneratedId(String processDefinitionKey) {
    String processDefinitionId = latestProcessDefinitionId(processDefinitionKey);
    assertFalse(
        processDefinitionId.startsWith(processDefinitionKey + ":"),
        "'%s' was deployed as '%s', so this fixture no longer exercises #36148"
            .formatted(processDefinitionKey, processDefinitionId));
  }

  /**
   * Reproduces a periodic-batch instance left behind by a server that died mid-run: the trigger
   * waits on its main-workflow child, and both process instances carry an exclusive-job lock owned
   * by an executor that no longer exists. Terminating the instance must remove the whole process
   * tree despite those locks and record the instance as FAILURE.
   */
  @Test
  void test_terminateStuckPeriodicBatchWorkflowInstance() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Tag tag = createClassificationWithTags(client, "stuckTag", 1).getFirst();
    String workflowName = periodicWorkflowName("tStuck");
    createPeriodicTagWorkflow(
        client,
        workflowName,
        tag.getClassification().getId(),
        TAG_APPROVAL_NODES_AND_EDGES.formatted("ApproveTag"));
    client.workflowDefinitions().trigger(workflowName);
    awaitOpenApprovalTaskForEntity(tag.getFullyQualifiedName());

    String workflowInstanceId = triggerRootInstance(workflowName).getBusinessKey();
    // The open task is visible before Flowable commits the run's process rows.
    List<String> processInstanceIds =
        await("trigger and main workflow of " + workflowInstanceId + " to be running")
            .atMost(Duration.ofSeconds(10))
            .until(
                () -> processInstanceIdsForBusinessKey(workflowInstanceId), ids -> ids.size() == 2);
    String deadExecutorLockOwner = "dead-executor-%s".formatted(UUID.randomUUID());
    awaitNoAsyncJobs(processInstanceIds);
    lockProcessInstances(processInstanceIds, deadExecutorLockOwner);
    assertEquals(
        List.of(deadExecutorLockOwner, deadExecutorLockOwner),
        processInstanceLockOwners(processInstanceIds));

    String terminatePath = terminatePath(workflowInstanceId);
    OpenMetadataException forbidden =
        assertThrows(
            OpenMetadataException.class,
            () -> executeWorkflowRequest(user3().client(), HttpMethod.POST, terminatePath, null));
    assertEquals(403, forbidden.getStatusCode());
    assertEquals(processInstanceIds, processInstanceIdsForBusinessKey(workflowInstanceId));

    HttpResponse<String> terminated = terminate(workflowInstanceId, "server died mid-run");
    assertEquals(200, terminated.statusCode(), terminated.body());
    JsonNode terminatedInstance = MAPPER.readTree(terminated.body());
    assertEquals(
        WorkflowInstance.WorkflowStatus.FAILURE.value(), terminatedInstance.get("status").asText());
    assertTrue(terminatedInstance.get("exception").asText().endsWith("server died mid-run"));
    assertTrue(processInstanceIdsForBusinessKey(workflowInstanceId).isEmpty());
    processInstanceIds.forEach(this::assertNoRuntimeRowsRemain);
    await("terminated instance to stay FAILURE")
        .during(Duration.ofSeconds(3))
        .atMost(Duration.ofSeconds(10))
        .until(
            () ->
                WorkflowInstance.WorkflowStatus.FAILURE
                    .value()
                    .equals(workflowInstanceStatus(client, workflowName, workflowInstanceId)));

    OpenMetadataException alreadyTerminated =
        assertThrows(
            OpenMetadataException.class,
            () -> executeWorkflowRequest(client, HttpMethod.POST, terminatePath, null));
    assertEquals(409, alreadyTerminated.getStatusCode());
  }

  /**
   * A batch-sink workflow holding an approval task that offers custom transitions is refused: such
   * an approval decides one entity at a time, while the sink writes the whole batch.
   */
  @Test
  void test_batchSinkWorkflowWithAnApprovalTaskIsRejected() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = periodicWorkflowName("tRefuse");
    CreateWorkflowDefinition request =
        MAPPER.readValue(
            PERIODIC_TAG_WORKFLOW.formatted(
                workflowName, UUID.randomUUID(), APPROVAL_BEFORE_BATCH_SINK_NODES),
            CreateWorkflowDefinition.class);

    OpenMetadataException rejected =
        assertThrows(
            OpenMetadataException.class,
            () -> executeWorkflowRequest(client, HttpMethod.POST, BASE_PATH, request));

    assertEquals(400, rejected.getStatusCode());
    assertTrue(
        rejected
            .getMessage()
            .contains(
                "Workflow '%s' writes its entities with a batch sink, so it runs once per batch"
                    .formatted(workflowName)),
        rejected.getMessage());
    assertTrue(
        rejected
            .getMessage()
            .contains(
                "approval node 'ApproveTag' offers custom transitions, which a batch approval does"
                    + " not support"),
        rejected.getMessage());
    assertTrue(
        rejected.getMessage().contains("set batchMode to false on the sink"),
        rejected.getMessage());
  }

  /**
   * Deploying a new version of a suspended workflow keeps it suspended: the update creates new
   * process-definition versions of its trigger, and they are suspended too, so the daily timer they
   * carry does not start it.
   */
  @Test
  void test_suspendedWorkflowStaysSuspendedWhenAnUpdateRedeploysIt() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = periodicWorkflowName("tSusp");
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(
                    DAILY_TAG_WORKFLOW.formatted(workflowName), CreateWorkflowDefinition.class)));
    trackWorkflowFromJson(created);
    waitForWorkflowDeployment(client, workflowName);
    executeWorkflowRequest(
        client, HttpMethod.PUT, "%s/name/%s/suspend".formatted(BASE_PATH, workflowName), Map.of());
    assertTrue(WorkflowHandler.getInstance().isWorkflowSuspended(workflowName));
    Set<String> suspendedTriggerIds = latestTriggerDefinitionIds(workflowName);

    executeWorkflowRequest(
        client,
        HttpMethod.PATCH,
        "%s/%s".formatted(BASE_PATH, created.get("id").asText()),
        MAPPER.readTree(
            "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"redeployed while suspended\"}]"));

    Set<String> redeployedTriggerIds =
        await("the update to deploy new trigger versions")
            .atMost(Duration.ofSeconds(30))
            .pollInterval(Duration.ofMillis(500))
            .until(
                () -> latestTriggerDefinitionIds(workflowName),
                ids -> !ids.isEmpty() && ids.stream().noneMatch(suspendedTriggerIds::contains));
    assertTrue(WorkflowHandler.getInstance().isWorkflowSuspended(workflowName));
    assertTrue(
        Boolean.TRUE.equals(client.workflowDefinitions().getByName(workflowName).getSuspended()));
    List<String> timerDefinitionIds =
        WorkflowHandler.getInstance().getManagementService().createTimerJobQuery().list().stream()
            .map(Job::getProcessDefinitionId)
            .filter(redeployedTriggerIds::contains)
            .toList();
    assertFalse(timerDefinitionIds.isEmpty(), "the daily trigger keeps its timer");

    CreateWorkflowDefinition putRequest =
        MAPPER
            .readValue(DAILY_TAG_WORKFLOW.formatted(workflowName), CreateWorkflowDefinition.class)
            .withDescription("redeployed by a PUT while suspended");
    executeWorkflowRequest(client, HttpMethod.PUT, BASE_PATH, putRequest);

    await("the PUT to deploy new trigger versions")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(500))
        .until(
            () -> latestTriggerDefinitionIds(workflowName),
            ids -> !ids.isEmpty() && ids.stream().noneMatch(redeployedTriggerIds::contains));
    assertTrue(WorkflowHandler.getInstance().isWorkflowSuspended(workflowName));
    assertTrue(
        Boolean.TRUE.equals(client.workflowDefinitions().getByName(workflowName).getSuspended()));
  }

  /**
   * Terminate gives up waiting for database rows a job holds after a bounded wait: with the main
   * workflow's execution rows locked by another transaction, as a job executing on another server
   * locks them, the delete is refused within seconds, the periodic-batch instance keeps running
   * with a stop request (202), and once the rows are free a second terminate deletes it.
   */
  @Test
  void test_terminateGivesUpWaitingForRowsAnotherTransactionHolds() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Tag tag = createClassificationWithTags(client, "heldTag", 1).getFirst();
    String workflowName = periodicWorkflowName("tHeld");
    createPeriodicTagWorkflow(
        client,
        workflowName,
        tag.getClassification().getId(),
        TAG_APPROVAL_NODES_AND_EDGES.formatted("ApproveTag"));
    client.workflowDefinitions().trigger(workflowName);
    awaitOpenApprovalTaskForEntity(tag.getFullyQualifiedName());
    String workflowInstanceId = triggerRootInstance(workflowName).getBusinessKey();
    List<String> processInstanceIds = processInstanceIdsForBusinessKey(workflowInstanceId);
    awaitNoAsyncJobs(processInstanceIds);

    try (ExecutionRowLock ignored = ExecutionRowLock.hold(processInstanceIds)) {
      Instant started = Instant.now();
      HttpResponse<String> refused = terminate(workflowInstanceId, "rows held");
      Duration waited = Duration.between(started, Instant.now());
      assertEquals(202, refused.statusCode(), refused.body());
      assertTrue(
          waited.compareTo(MAX_TERMINATE_WAIT) < 0,
          "terminate waited %s for the held rows".formatted(waited));
    }

    HttpResponse<String> terminated = terminate(workflowInstanceId, "rows free");
    assertEquals(200, terminated.statusCode(), terminated.body());
    assertTrue(processInstanceIdsForBusinessKey(workflowInstanceId).isEmpty());
  }

  @Test
  void test_deleteWorkflowDefinition(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> createRequest = buildMinimalWorkflowRequest(ns.prefix("deleteWorkflow"));
    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, createRequest, RequestOptions.builder().build());

    JsonNode created = MAPPER.readTree(createResponse);
    String workflowId = created.get("id").asText();

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            BASE_PATH + "/" + workflowId,
            null,
            RequestOptions.builder().build());

    assertThrows(
        Exception.class,
        () ->
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    BASE_PATH + "/" + workflowId,
                    null,
                    RequestOptions.builder().build()));
  }

  @Test
  void test_listWorkflowDefinitionsWithPagination(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    for (int i = 0; i < 3; i++) {
      Map<String, Object> createRequest =
          buildMinimalWorkflowRequest(ns.prefix("listWorkflow" + i));
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.POST, BASE_PATH, createRequest, RequestOptions.builder().build());
    }

    RequestOptions options = RequestOptions.builder().queryParam("limit", "100").build();
    String response =
        client.getHttpClient().executeForString(HttpMethod.GET, BASE_PATH, null, options);

    assertNotNull(response);
    JsonNode root = MAPPER.readTree(response);
    assertTrue(root.has("data"));
    assertTrue(root.get("data").size() >= 3);
  }

  /**
   * The definition API judges a workflow on validate, create and update: one row per request, with
   * the message of the rule that refuses it, or none when it is accepted. Accepted rows that store
   * a workflow use a periodic trigger that is never scheduled.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("judgedWorkflowRequests")
  void test_WorkflowValidationEndpoint(String row, JudgedRequest judged, TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String name = ns.prefix(judged.name());
    if (judged.stored() != null) {
      String stored =
          client
              .getHttpClient()
              .executeForString(
                  HttpMethod.PUT,
                  BASE_PATH,
                  workflowBody(name, judged.stored()),
                  RequestOptions.builder().build());
      assertNotNull(stored);
      trackWorkflowFromJson(MAPPER.readTree(stored));
    }
    Map<String, Object> body = workflowBody(name, judged.request());
    if (judged.refusal() == null) {
      JsonNode accepted =
          MAPPER.readTree(
              client
                  .getHttpClient()
                  .executeForString(
                      judged.method(), judged.path(), body, RequestOptions.builder().build()));
      assertAccepted(judged, name, body, accepted);
    } else {
      OpenMetadataException refused =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  client
                      .getHttpClient()
                      .executeForString(
                          judged.method(), judged.path(), body, RequestOptions.builder().build()));
      assertEquals(400, refused.getStatusCode(), refused.getMessage());
      assertTrue(refused.getMessage().contains(judged.refusal()), refused.getMessage());
    }
  }

  /** A request the definition API judges, and the refusal it must answer, or null to accept it. */
  private record JudgedRequest(
      HttpMethod method, String path, String name, String stored, String request, String refusal) {}

  private void assertAccepted(
      JudgedRequest judged, String name, Map<String, Object> body, JsonNode accepted) {
    if (judged.path().endsWith("/validate")) {
      assertEquals("valid", accepted.path("status").asText(), accepted.toString());
    } else {
      trackWorkflowFromJson(accepted);
      assertEquals(name, accepted.get("name").asText());
      assertEquals(body.get("displayName"), accepted.get("displayName").asText());
      assertEquals(((List<?>) body.get("nodes")).size(), accepted.get("nodes").size());
    }
  }

  private static Map<String, Object> workflowBody(String name, String json) throws Exception {
    Map<String, Object> body = MAPPER.readValue(json, LinkedHashMap.class);
    body.put("name", name);
    return body;
  }

  private static final String VALIDATE_PATH = BASE_PATH + "/validate";

  private static final String START_NODE =
      """
      {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"}""";

  private static final String END_NODE =
      """
      {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}""";

  private static final String NEVER_SCHEDULED_TRIGGER =
      """
      {"type": "periodicBatchEntity",
       "config": {"entityTypes": ["table"], "batchSize": 100,
                  "schedule": {"scheduleTimeline": "None"}}}""";

  private static String setTagsNode(String name) {
    return """
        {"type": "automatedTask", "subType": "setEntityAttributeTask", "name": "%s",
         "config": {"fieldName": "tags", "fieldValue": "Test"}}"""
        .formatted(name);
  }

  private static String edgeJson(String from, String to) {
    return "{\"from\": \"%s\", \"to\": \"%s\"}".formatted(from, to);
  }

  private static String edgeJson(String from, String to, String condition) {
    return "{\"from\": \"%s\", \"to\": \"%s\", \"condition\": \"%s\"}"
        .formatted(from, to, condition);
  }

  private static String workflowJson(
      String displayName, String trigger, List<String> nodes, List<String> edges) {
    return """
        {"displayName": "%s", "description": "%s", "trigger": %s, "nodes": [%s], "edges": [%s]}"""
        .formatted(
            displayName, displayName, trigger, String.join(",", nodes), String.join(",", edges));
  }

  /**
   * A periodic workflow without a sink whose checks both continue runs once per batch: each check
   * splits the batch into its true and false entities, and Flowable runs every branch that has
   * entities, so each table takes the same path it would take run on its own.
   */
  @Test
  void test_branchingPeriodicWorkflowRoutesEveryEntityOfTheBatchDownItsOwnBranch(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Map<String, String> expectedDescriptions = new LinkedHashMap<>();
    expectedDescriptions.put("goldTableA", GOLD_BRANCH_DESCRIPTION);
    expectedDescriptions.put("goldTableB", GOLD_BRANCH_DESCRIPTION);
    expectedDescriptions.put("silverTable", SILVER_BRANCH_DESCRIPTION);
    expectedDescriptions.put("plainTable", NO_BRANCH_DESCRIPTION);
    Map<Table, String> tables = new LinkedHashMap<>();
    expectedDescriptions.forEach(
        (name, description) ->
            tables.put(
                TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), name),
                description));
    tables
        .keySet()
        .forEach(
            table ->
                waitForEntityIndexedInSearch(
                    client, "table_search_index", table.getFullyQualifiedName()));
    String workflowName = periodicWorkflowName("tBranch");
    createPeriodicWorkflow(
        client,
        workflowName,
        new BatchScope(Entity.TABLE, "databaseSchema.id", schema.getId()),
        BRANCHING_CHECK_NODES);
    client.workflowDefinitions().trigger(workflowName);

    JsonNode instance = awaitOnlyInstanceEnded(client, workflowName);
    assertEquals(
        WorkflowInstance.WorkflowStatus.FINISHED.value(),
        instance.path("status").asText(),
        instance.toString());
    tables.forEach(
        (table, description) ->
            assertEquals(
                description,
                client.tables().get(table.getId().toString(), "").getDescription(),
                table.getName()));
  }

  /**
   * A periodic workflow with an approval node asks for every entity of the run in one batch
   * approval task. A reviewer approves some entities and rejects the rest at once; each batch then
   * resumes and sends its approved and rejected entities down their own edges, and the task
   * completes once nothing is pending.
   */
  @Test
  void test_periodicApprovalDecidesEveryEntityOfTheRunInOneTask(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    List<Table> toApprove =
        List.of(
            TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "approveA"),
            TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "approveB"));
    Table toReject = TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "rejectC");
    Stream.concat(toApprove.stream(), Stream.of(toReject))
        .forEach(
            table ->
                waitForEntityIndexedInSearch(
                    client, "table_search_index", table.getFullyQualifiedName()));
    String workflowName = periodicWorkflowName("tBatchAppr");
    createPeriodicWorkflow(
        client,
        workflowName,
        new BatchScope(Entity.TABLE, "databaseSchema.id", schema.getId()),
        batchApprovalNodes());
    client.workflowDefinitions().trigger(workflowName);

    String taskId = awaitBatchApprovalTask(client, workflowName).path("id").asText();
    awaitAllItemsAdded(client, taskId, 3);
    Set<String> approveIds = itemIdsOf(client, taskId, toApprove);
    decideBatchItems(
        client,
        taskId,
        "{\"decision\":\"Approve\",\"itemIds\":%s}"
            .formatted(MAPPER.writeValueAsString(approveIds)));
    JsonNode summary =
        decideBatchItems(client, taskId, "{\"decision\":\"Reject\",\"remaining\":true}");

    assertEquals(0, summary.path("pending").asInt(), summary.toString());
    assertEquals(2, summary.path("approved").asInt(), summary.toString());
    assertEquals(1, summary.path("rejected").asInt(), summary.toString());
    JsonNode instance = awaitOnlyInstanceEnded(client, workflowName);
    assertEquals(
        WorkflowInstance.WorkflowStatus.FINISHED.value(),
        instance.path("status").asText(),
        instance.toString());
    toApprove.forEach(
        table ->
            assertEquals(
                BATCH_APPROVED_DESCRIPTION,
                client.tables().get(table.getId().toString(), "").getDescription(),
                table.getName()));
    assertEquals(
        BATCH_REJECTED_DESCRIPTION,
        client.tables().get(toReject.getId().toString(), "").getDescription());
    assertEquals(
        "Completed",
        MAPPER
            .readTree(executeWorkflowRequest(client, HttpMethod.GET, "/v1/tasks/" + taskId, null))
            .path("status")
            .asText());
  }

  /**
   * With one entity per batch, each batch of the run adds its entity to the same task while the
   * others wait beside it; one decision on every remaining item releases all of them.
   */
  @Test
  void test_periodicApprovalCollectsEveryBatchOfTheRunIntoOneTask(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    List<Table> tables =
        IntStream.range(0, 3)
            .mapToObj(
                i ->
                    TableTestFactory.createWithName(
                        ns, schema.getFullyQualifiedName(), "perBatch%d".formatted(i)))
            .toList();
    tables.forEach(
        table ->
            waitForEntityIndexedInSearch(
                client, "table_search_index", table.getFullyQualifiedName()));
    String workflowName = periodicWorkflowName("tOneTaskBatches");
    createPeriodicWorkflowOfBatchSize(
        client,
        workflowName,
        new BatchScope(Entity.TABLE, "databaseSchema.id", schema.getId()),
        batchApprovalNodes(),
        1);
    client.workflowDefinitions().trigger(workflowName);

    Task approval =
        client.tasks().get(awaitBatchApprovalTask(client, workflowName).path("id").asText());
    awaitAllItemsAdded(client, approval.getId().toString(), tables.size());
    long waitingBatches =
        WorkflowHandler.getInstance()
            .getRuntimeService()
            .createProcessInstanceQuery()
            .processDefinitionKey(workflowName)
            .processInstanceBusinessKey(approval.getWorkflowInstanceId().toString())
            .count();
    JsonNode summary =
        decideBatchItems(
            client, approval.getId().toString(), "{\"decision\":\"Approve\",\"remaining\":true}");

    assertEquals(3, waitingBatches, "One batch per entity waits on the task");
    assertEquals(3, summary.path("approved").asInt(), summary.toString());
    assertEquals(
        WorkflowInstance.WorkflowStatus.FINISHED.value(),
        awaitOnlyInstanceEnded(client, workflowName).path("status").asText());
    tables.forEach(
        table ->
            assertEquals(
                BATCH_APPROVED_DESCRIPTION,
                client.tables().get(table.getId().toString(), "").getDescription(),
                table.getName()));
  }

  /**
   * A decided item may have released its batch, so a second vote on it is refused, while the task
   * stays open for the item still pending, instead of changing an outcome already acted on.
   */
  @Test
  void test_batchApprovalRefusesAVoteOnADecidedItem(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table table = TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "decided");
    Table undecided =
        TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "undecided");
    waitForEntityIndexedInSearch(client, "table_search_index", table.getFullyQualifiedName());
    waitForEntityIndexedInSearch(client, "table_search_index", undecided.getFullyQualifiedName());
    String workflowName = periodicWorkflowName("tDecidedItem");
    createPeriodicWorkflow(
        client,
        workflowName,
        new BatchScope(Entity.TABLE, "databaseSchema.id", schema.getId()),
        batchApprovalNodes());
    client.workflowDefinitions().trigger(workflowName);
    String taskId = awaitBatchApprovalTask(client, workflowName).path("id").asText();
    awaitAllItemsAdded(client, taskId, 2);
    String itemIds = MAPPER.writeValueAsString(itemIdsOf(client, taskId, List.of(table)));
    decideBatchItems(
        client, taskId, "{\"decision\":\"Approve\",\"itemIds\":%s}".formatted(itemIds));

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                decideBatchItems(
                    client, taskId, "{\"decision\":\"Reject\",\"itemIds\":%s}".formatted(itemIds)));

    JsonNode summary =
        MAPPER.readTree(
            executeWorkflowRequest(
                client, HttpMethod.GET, "/v1/tasks/%s/batchItems/summary".formatted(taskId), null));
    assertEquals(409, refused.getStatusCode(), refused.getMessage());
    assertEquals(1, summary.path("approved").asInt(), summary.toString());
    assertEquals(1, summary.path("pending").asInt(), summary.toString());
  }

  /** A user the approval's rule did not pick decides none of its items. */
  @Test
  void test_batchApprovalRefusesAUserTheRuleDidNotPick(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table table = TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "notPicked");
    waitForEntityIndexedInSearch(client, "table_search_index", table.getFullyQualifiedName());
    String workflowName = periodicWorkflowName("tNotPicked");
    createPeriodicWorkflow(
        client,
        workflowName,
        new BatchScope(Entity.TABLE, "databaseSchema.id", schema.getId()),
        batchApprovalNodes());
    client.workflowDefinitions().trigger(workflowName);
    String taskId = awaitBatchApprovalTask(client, workflowName).path("id").asText();
    awaitAllItemsAdded(client, taskId, 1);

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                decideBatchItems(
                    SdkClients.user2Client(),
                    taskId,
                    "{\"decision\":\"Approve\",\"remaining\":true}"));

    assertEquals(403, refused.getStatusCode(), refused.getMessage());
    assertEquals(
        1,
        MAPPER
            .readTree(
                executeWorkflowRequest(
                    client,
                    HttpMethod.GET,
                    "/v1/tasks/%s/batchItems/summary".formatted(taskId),
                    null))
            .path("pending")
            .asInt());
  }

  /**
   * An approval whose rule picks no one approves automatically when it runs once per entity, so a
   * batch approval does the same: every entity is approved at once and no task is opened.
   */
  @Test
  void test_periodicApprovalWithNoOneToAskApprovesEveryEntityAtOnce(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table table = TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "noOne");
    waitForEntityIndexedInSearch(client, "table_search_index", table.getFullyQualifiedName());
    String workflowName = periodicWorkflowName("tNoOneToAsk");
    createPeriodicWorkflow(
        client,
        workflowName,
        new BatchScope(Entity.TABLE, "databaseSchema.id", schema.getId()),
        UNASSIGNED_BATCH_APPROVAL_NODES);
    client.workflowDefinitions().trigger(workflowName);

    JsonNode instance = awaitOnlyInstanceEnded(client, workflowName);

    assertEquals(
        WorkflowInstance.WorkflowStatus.FINISHED.value(),
        instance.path("status").asText(),
        instance.toString());
    assertEquals(
        BATCH_APPROVED_DESCRIPTION,
        client.tables().get(table.getId().toString(), "").getDescription());
    assertEquals(
        0,
        MAPPER
            .readTree(
                executeWorkflowRequest(
                    client,
                    HttpMethod.GET,
                    "/v1/tasks?type=BatchApproval&aboutEntity=%s".formatted(workflowName),
                    null))
            .path("data")
            .size());
  }

  private void createPeriodicWorkflowOfBatchSize(
      OpenMetadataClient client,
      String workflowName,
      BatchScope scope,
      String nodesAndEdges,
      int batchSize)
      throws IOException {
    String workflowJson =
        PERIODIC_BATCH_WORKFLOW
            .formatted(
                workflowName,
                scope.entityType(),
                scope.parentIdField(),
                scope.parentId(),
                nodesAndEdges)
            .replace("\"batchSize\": 10", "\"batchSize\": %d".formatted(batchSize));
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class)));
    trackWorkflowFromJson(created);
    waitForWorkflowDeployment(client, workflowName);
  }

  private JsonNode awaitBatchApprovalTask(OpenMetadataClient client, String workflowName) {
    String path = "/v1/tasks?type=BatchApproval&aboutEntity=%s".formatted(workflowName);
    return await("the batch approval task of %s".formatted(workflowName))
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () ->
                MAPPER
                    .readTree(executeWorkflowRequest(client, HttpMethod.GET, path, null))
                    .path("data"),
            tasks -> tasks.size() == 1)
        .get(0);
  }

  // Items are decided only once the run has added all of them.
  private void awaitAllItemsAdded(OpenMetadataClient client, String taskId, int expected) {
    String path = "/v1/tasks/%s/batchItems/summary".formatted(taskId);
    await("every entity added to task %s".formatted(taskId))
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () -> MAPPER.readTree(executeWorkflowRequest(client, HttpMethod.GET, path, null)),
            summary ->
                !summary.path("collecting").asBoolean(true)
                    && summary.path("pending").asInt() == expected);
  }

  private Set<String> itemIdsOf(OpenMetadataClient client, String taskId, List<Table> tables)
      throws IOException {
    Set<String> ids =
        tables.stream().map(table -> table.getId().toString()).collect(Collectors.toSet());
    JsonNode items =
        MAPPER
            .readTree(
                executeWorkflowRequest(
                    client,
                    HttpMethod.GET,
                    "/v1/tasks/%s/batchItems?limit=50".formatted(taskId),
                    null))
            .path("data");
    return StreamSupport.stream(items.spliterator(), false)
        .filter(item -> ids.contains(item.path("entity").path("id").asText()))
        .map(item -> item.path("id").asText())
        .collect(Collectors.toSet());
  }

  private JsonNode decideBatchItems(OpenMetadataClient client, String taskId, String body)
      throws IOException {
    return MAPPER.readTree(
        executeWorkflowRequest(
            client,
            HttpMethod.POST,
            "/v1/tasks/%s/batchItems/decide".formatted(taskId),
            MAPPER.readTree(body)));
  }

  /**
   * The approval task is complete except for its assignees, which the schema requires, so the
   * request is refused before its graph is judged. An approval task is accepted on every entity
   * type (the accepted shapes of test_CreatePeriodicBatchWorkflow).
   */
  private static String approvalWithoutAssignees(String trigger) {
    String approval =
        """
        {"name": "userApproval", "displayName": "User Approval", "type": "userTask",
         "subType": "userApprovalTask",
         "config": {"approvalThreshold": 1, "rejectionThreshold": 1}}""";
    return workflowJson(
        "Approval Without Assignees",
        trigger,
        List.of(
            START_NODE,
            approval,
            "{\"name\": \"endApproved\", \"type\": \"endEvent\", \"subType\": \"endEvent\"}",
            "{\"name\": \"endRejected\", \"type\": \"endEvent\", \"subType\": \"endEvent\"}"),
        List.of(
            edgeJson("start", "userApproval"),
            edgeJson("userApproval", "endApproved", "approve"),
            edgeJson("userApproval", "endRejected", "reject")));
  }

  private static Stream<Arguments> judgedWorkflowRequests() {
    String checkDescription =
        """
        {"name": "checkTask", "displayName": "Check Task", "type": "automatedTask",
         "subType": "checkEntityAttributesTask",
         "config": {"rules": "{\\"!!\\":{\\"var\\":\\"description\\"}}"},
         "input": ["relatedEntity"], "inputNamespaceMap": {"relatedEntity": "global"},
         "output": ["result"], "branches": ["true", "false"]}""";
    String check1 =
        """
        {"name": "check1", "displayName": "Check 1", "type": "automatedTask",
         "subType": "checkEntityAttributesTask",
         "config": {"rules": "{\\"!!\\":{\\"var\\":\\"description\\"}}"},
         "output": ["result"], "branches": ["true", "false"]}""";
    String check2 =
        """
        {"name": "check2", "displayName": "Check 2", "type": "automatedTask",
         "subType": "checkEntityAttributesTask",
         "config": {"rules": "{\\"!!\\":{\\"var\\":\\"owners\\"}}"},
         "output": ["result"], "branches": ["true", "false"]}""";
    String updateDescription =
        """
        {"name": "UpdateDescription", "displayName": "Update Description",
         "description": "Update entity description", "type": "automatedTask",
         "subType": "setEntityAttributeTask",
         "config": {"fieldName": "description", "fieldValue": "Updated by workflow"}}""";
    String straight =
        workflowJson(
            "Update Test Workflow",
            NEVER_SCHEDULED_TRIGGER,
            List.of(START_NODE, setTagsNode("task1"), END_NODE),
            List.of(edgeJson("start", "task1"), edgeJson("task1", "end")));
    return Stream.of(
        Arguments.of(
            "validate accepts a check task with both branches",
            new JudgedRequest(
                HttpMethod.POST,
                VALIDATE_PATH,
                "validTestWorkflow",
                null,
                workflowJson(
                    "Valid Test Workflow",
                    """
                    {"type": "eventBasedEntity",
                     "config": {"entityTypes": ["glossaryTerm"], "events": ["Created", "Updated"]}}""",
                    List.of(START_NODE, checkDescription, END_NODE),
                    List.of(
                        edgeJson("start", "checkTask"),
                        edgeJson("checkTask", "end", "true"),
                        edgeJson("checkTask", "end", "false"))),
                null)),
        Arguments.of(
            "validate refuses a cycle of automated tasks",
            new JudgedRequest(
                HttpMethod.POST,
                VALIDATE_PATH,
                "cyclicWorkflow",
                null,
                workflowJson(
                    "Cyclic Workflow",
                    """
                    {"type": "eventBasedEntity",
                     "config": {"entityTypes": ["table"], "events": ["Created"]}}""",
                    List.of(START_NODE, check1, check2, END_NODE),
                    List.of(
                        edgeJson("start", "check1"),
                        edgeJson("check1", "check2", "true"),
                        edgeJson("check2", "check1", "false"),
                        edgeJson("check2", "end", "true"))),
                "contains a cycle")),
        Arguments.of(
            "create refuses an edge to a node that does not exist",
            new JudgedRequest(
                HttpMethod.POST,
                BASE_PATH,
                "invalidWorkflow",
                null,
                workflowJson(
                    "Invalid Workflow",
                    """
                    {"type": "eventBasedEntity",
                     "config": {"entityTypes": ["table"], "events": ["Created"]}}""",
                    List.of(START_NODE, updateDescription),
                    List.of(edgeJson("start", "NonExistentNode"))),
                "edge to non-existent node: 'NonExistentNode'")),
        Arguments.of(
            "create refuses an approval task without assignees on a database trigger",
            new JudgedRequest(
                HttpMethod.POST,
                BASE_PATH,
                "databaseApprovalWorkflow",
                null,
                approvalWithoutAssignees(
                    """
                    {"type": "eventBasedEntity",
                     "config": {"entityTypes": ["database"], "events": ["Created"]}}"""),
                "query param assignees must not be null")),
        Arguments.of(
            "create refuses an approval task without assignees on a multi-entity trigger",
            new JudgedRequest(
                HttpMethod.POST,
                BASE_PATH,
                "multiEntityEventBasedApprovalWorkflow",
                null,
                approvalWithoutAssignees(
                    """
                    {"type": "eventBasedEntity",
                     "config": {"entityTypes": ["table", "database", "dashboard"],
                                "events": ["Created", "Updated"]}}"""),
                "query param assignees must not be null")),
        Arguments.of(
            "create refuses an approval task without assignees on a mixed-entity trigger",
            new JudgedRequest(
                HttpMethod.POST,
                BASE_PATH,
                "mixedEntityApprovalWorkflow",
                null,
                approvalWithoutAssignees(
                    """
                    {"type": "eventBasedEntity",
                     "config": {"entityTypes": ["glossaryTerm", "table"], "events": ["Created"]}}"""),
                "query param assignees must not be null")),
        Arguments.of(
            "create refuses a cycle of automated tasks",
            new JudgedRequest(
                HttpMethod.POST,
                BASE_PATH,
                "testCyclicValidation",
                null,
                workflowJson(
                    "Cyclic Workflow",
                    NEVER_SCHEDULED_TRIGGER,
                    List.of(START_NODE, setTagsNode("task1"), setTagsNode("task2"), END_NODE),
                    List.of(
                        edgeJson("start", "task1"),
                        edgeJson("task1", "task2"),
                        edgeJson("task2", "task1"),
                        edgeJson("task2", "end"))),
                "contains a cycle")),
        Arguments.of(
            "create refuses two nodes with the same id",
            new JudgedRequest(
                HttpMethod.POST,
                BASE_PATH,
                "testDuplicateNodeValidation",
                null,
                workflowJson(
                    "Duplicate Node Workflow",
                    NEVER_SCHEDULED_TRIGGER,
                    List.of(START_NODE, setTagsNode("task1"), setTagsNode("task1"), END_NODE),
                    List.of(edgeJson("start", "task1"), edgeJson("task1", "end"))),
                "duplicate node ID")),
        Arguments.of(
            "create accepts a straight graph",
            new JudgedRequest(
                HttpMethod.POST,
                BASE_PATH,
                "testPrepareValidation",
                null,
                workflowJson(
                    "Valid Prepare Workflow",
                    NEVER_SCHEDULED_TRIGGER,
                    List.of(START_NODE, setTagsNode("task1"), END_NODE),
                    List.of(edgeJson("start", "task1"), edgeJson("task1", "end"))),
                null)),
        Arguments.of(
            "update refuses a cycle of automated tasks",
            new JudgedRequest(
                HttpMethod.PUT,
                BASE_PATH,
                "testUpdateValidation",
                straight,
                workflowJson(
                    "Update Test Workflow",
                    NEVER_SCHEDULED_TRIGGER,
                    List.of(START_NODE, setTagsNode("task1"), setTagsNode("task2"), END_NODE),
                    List.of(
                        edgeJson("start", "task1"),
                        edgeJson("task1", "task2"),
                        edgeJson("task2", "task1"),
                        edgeJson("task1", "end"))),
                "contains a cycle")),
        Arguments.of(
            "update accepts a longer graph",
            new JudgedRequest(
                HttpMethod.PUT,
                BASE_PATH,
                "testUpdateValidationAccepted",
                straight,
                workflowJson(
                    "Updated Test Workflow",
                    NEVER_SCHEDULED_TRIGGER,
                    List.of(START_NODE, setTagsNode("task1"), setTagsNode("task2"), END_NODE),
                    List.of(
                        edgeJson("start", "task1"),
                        edgeJson("task1", "task2"),
                        edgeJson("task2", "end"))),
                null)));
  }

  @Test
  void test_CreateWorkflowWithoutEntityTypes(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> triggerConfig = new HashMap<>();
    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "eventBasedEntity");
    trigger.put("output", List.of());
    trigger.put("config", triggerConfig);

    Map<String, Object> createRequest = new HashMap<>();
    createRequest.put("name", ns.prefix("Test"));
    createRequest.put("displayName", "Test-1");
    createRequest.put("description", "string");
    createRequest.put("trigger", trigger);
    createRequest.put("nodes", List.of());
    createRequest.put("edges", List.of());

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, createRequest, RequestOptions.builder().build());

    assertNotNull(createResponse);
    JsonNode created = MAPPER.readTree(createResponse);
    assertTrue(created.has("id"));
    assertEquals(ns.prefix("Test"), created.get("name").asText());
    assertEquals("Test-1", created.get("displayName").asText());
    assertEquals("string", created.get("description").asText());

    Map<String, Object> updateRequest = new HashMap<>();
    updateRequest.put("name", ns.prefix("Test"));
    updateRequest.put("displayName", "Test-1-Updated");
    updateRequest.put("description", "updated string");
    updateRequest.put("trigger", trigger);
    updateRequest.put("nodes", List.of());
    updateRequest.put("edges", List.of());

    String updateResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.PUT, BASE_PATH, updateRequest, RequestOptions.builder().build());

    assertNotNull(updateResponse);
    JsonNode updated = MAPPER.readTree(updateResponse);
    assertEquals(ns.prefix("Test"), updated.get("name").asText());
    assertEquals("Test-1-Updated", updated.get("displayName").asText());
    assertEquals("updated string", updated.get("description").asText());
  }

  @Test
  void test_SuspendAndResumeWorkflow(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> createRequest = buildMinimalWorkflowRequest(ns.prefix("suspendWorkflow"));
    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, createRequest, RequestOptions.builder().build());

    JsonNode created = MAPPER.readTree(createResponse);
    String workflowId = created.get("id").asText();
    String workflowName = created.get("name").asText();
    waitForWorkflowDeployment(client, workflowName);

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            BASE_PATH + "/name/" + workflowName + "/suspend",
            new HashMap<>(),
            RequestOptions.builder().build());

    awaitWorkflowSuspended(client, workflowId, true);

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            BASE_PATH + "/name/" + workflowName + "/resume",
            new HashMap<>(),
            RequestOptions.builder().build());

    awaitWorkflowSuspended(client, workflowId, false);
  }

  /**
   * Flowable timers carry no zone, so a periodic schedule in a zone other than the server's is
   * refused. The refusal has to happen in prepare: the trigger is only built in postCreate, after
   * the definition is stored, so a later failure would leave an undeployable definition behind.
   */
  @Test
  void test_PeriodicBatchWorkflowRejectsForeignTimezoneBeforeStoring(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ZoneId foreign =
        ZoneId.of("Asia/Tokyo").getRules().equals(ZoneId.systemDefault().getRules())
            ? ZoneId.of("Europe/Berlin")
            : ZoneId.of("Asia/Tokyo");
    String name = ns.prefix("periodicForeignZone");
    Map<String, Object> schedule = new HashMap<>();
    schedule.put("scheduleTimeline", "Custom");
    schedule.put("cronExpression", "0 2 * * *");
    schedule.put("timezone", foreign.getId());
    Map<String, Object> request = periodicWorkflowRequest(name, schedule);

    OpenMetadataException rejected =
        assertThrows(
            OpenMetadataException.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.POST, BASE_PATH, request, RequestOptions.builder().build()));

    assertEquals(400, rejected.getStatusCode());
    assertTrue(rejected.getMessage().contains(foreign.getId()));
    OpenMetadataException notStored =
        assertThrows(
            OpenMetadataException.class, () -> client.workflowDefinitions().getByName(name, null));
    assertEquals(404, notStored.getStatusCode());
  }

  private static Map<String, Object> periodicWorkflowRequest(
      String name, Map<String, Object> schedule) {
    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> setFieldNode = new HashMap<>();
    setFieldNode.put("name", "setDescription");
    setFieldNode.put("displayName", "Set Description");
    setFieldNode.put("type", "automatedTask");
    setFieldNode.put("subType", "setEntityAttributeTask");
    Map<String, Object> setFieldConfig = new HashMap<>();
    setFieldConfig.put("fieldName", "description");
    setFieldConfig.put("fieldValue", "Updated by workflow");
    setFieldNode.put("config", setFieldConfig);

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "setDescription");
    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "setDescription");
    edge2.put("to", "end");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("batchSize", 100);
    triggerConfig.put("schedule", schedule);
    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "periodicBatchEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> request = new HashMap<>();
    request.put("name", name);
    request.put("displayName", "Periodic Batch Workflow");
    request.put("description", "Periodic batch workflow with a schedule timezone");
    request.put("trigger", trigger);
    request.put("nodes", List.of(startNode, setFieldNode, endNode));
    request.put("edges", List.of(edge1, edge2));
    return request;
  }

  /**
   * The workflow shapes the definition API stores and echoes back: one row per trigger or node
   * shape. Periodic triggers are never scheduled, and an event trigger gets a filter that admits
   * only entities named after the workflow, which no entity is, so no row acts on shared entities.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("acceptedWorkflowShapes")
  void test_CreatePeriodicBatchWorkflow(
      String shape, String baseName, String json, TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String name = ns.prefix(baseName);
    Map<String, Object> request = workflowBody(name, json);
    Map<String, Object> trigger = (Map<String, Object>) request.get("trigger");
    Map<String, Object> triggerConfig = (Map<String, Object>) trigger.get("config");
    if ("eventBasedEntity".equals(trigger.get("type"))) {
      Map<String, String> filter = new HashMap<>();
      for (Object entityType : (List<?>) triggerConfig.get("entityTypes")) {
        filter.putAll(ownEntitiesFilter(entityType.toString(), name));
      }
      triggerConfig.put("filter", filter);
    }

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, request, RequestOptions.builder().build());

    JsonNode created = MAPPER.readTree(response);
    trackWorkflowFromJson(created);
    assertEquals(name, created.get("name").asText());
    assertEquals(trigger.get("type"), created.get("trigger").get("type").asText());
    assertEquals(((List<?>) request.get("nodes")).size(), created.get("nodes").size());
    if (triggerConfig != null && triggerConfig.containsKey("entityTypes")) {
      assertEquals(
          triggerConfig.get("entityTypes"),
          MAPPER.convertValue(created.get("trigger").get("config").get("entityTypes"), List.class));
    }
    if (triggerConfig != null && triggerConfig.containsKey("filters")) {
      assertTrue(created.get("trigger").get("config").has("filters"));
    }
  }

  private static Stream<Arguments> acceptedWorkflowShapes() {
    String setDescription =
        """
        {"name": "setDescription", "displayName": "Set Description", "type": "automatedTask",
         "subType": "setEntityAttributeTask",
         "config": {"fieldName": "description", "fieldValue": "Updated by workflow"}}""";
    String approval =
        """
        {"name": "ApproveEntity", "displayName": "Approve Entity", "type": "userTask",
         "subType": "userApprovalTask",
         "config": {"assignees": {"addReviewers": true, "addOwners": false, "candidates": []},
                    "approvalThreshold": 1, "rejectionThreshold": 1}}""";
    List<String> approvalNodes =
        List.of(
            START_NODE,
            approval,
            "{\"name\": \"endApproved\", \"type\": \"endEvent\", \"subType\": \"endEvent\"}",
            "{\"name\": \"endRejected\", \"type\": \"endEvent\", \"subType\": \"endEvent\"}");
    List<String> approvalEdges =
        List.of(
            edgeJson("start", "ApproveEntity"),
            edgeJson("ApproveEntity", "endApproved", "approve"),
            edgeJson("ApproveEntity", "endRejected", "reject"));
    List<String> straightEdges =
        List.of(edgeJson("start", "setDescription"), edgeJson("setDescription", "end"));
    return Stream.of(
        Arguments.of(
            "periodic batch trigger",
            "periodicBatchWorkflow",
            workflowJson(
                "Periodic Batch Workflow",
                NEVER_SCHEDULED_TRIGGER,
                List.of(START_NODE, setDescription, END_NODE),
                straightEdges)),
        Arguments.of(
            "event trigger",
            "eventBasedWorkflow",
            workflowJson(
                "Event Based Workflow",
                """
                {"type": "eventBasedEntity",
                 "config": {"entityTypes": ["glossaryTerm"], "events": ["Created", "Updated"]}}""",
                List.of(START_NODE, setDescription, END_NODE),
                straightEdges)),
        Arguments.of(
            "check entity attributes task",
            "checkAttributesWorkflow",
            workflowJson(
                "Check Attributes Workflow",
                NEVER_SCHEDULED_TRIGGER,
                List.of(
                    START_NODE,
                    """
                    {"name": "checkDescription", "displayName": "Check Description",
                     "type": "automatedTask", "subType": "checkEntityAttributesTask",
                     "config": {"rules": "{\\"!!\\":{\\"var\\":\\"description\\"}}"},
                     "output": ["result"], "branches": ["true", "false"]}""",
                    END_NODE),
                List.of(
                    edgeJson("start", "checkDescription"),
                    edgeJson("checkDescription", "end", "true"),
                    edgeJson("checkDescription", "end", "false")))),
        Arguments.of(
            "set entity certification task",
            "certificationWorkflow",
            workflowJson(
                "Certification Workflow",
                """
                {"type": "periodicBatchEntity",
                 "config": {"entityTypes": ["table"], "batchSize": 50,
                            "schedule": {"scheduleTimeline": "None"}},
                 "output": ["relatedEntity", "updatedBy"]}""",
                List.of(
                    START_NODE,
                    """
                    {"name": "setCertification", "displayName": "Set Certification",
                     "type": "automatedTask", "subType": "setEntityCertificationTask",
                     "config": {"certification": "Certification.Gold"},
                     "input": ["relatedEntity", "updatedBy"],
                     "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"}}""",
                    END_NODE),
                List.of(
                    edgeJson("start", "setCertification"), edgeJson("setCertification", "end")))),
        Arguments.of(
            "periodic batch filters",
            "filteredWorkflow",
            workflowJson(
                "Filtered Workflow",
                """
                {"type": "periodicBatchEntity",
                 "config": {"entityTypes": ["table"], "batchSize": 100,
                            "filters": {"table": "{\\"query\\":{\\"exists\\":{\\"field\\":\\"description\\"}}}"},
                            "schedule": {"scheduleTimeline": "None"}}}""",
                List.of(START_NODE, END_NODE),
                List.of(edgeJson("start", "end")))),
        Arguments.of(
            "several entity types",
            "multiEntityWorkflow",
            workflowJson(
                "Multi Entity Workflow",
                """
                {"type": "periodicBatchEntity",
                 "config": {"entityTypes": ["table", "topic", "dashboard"], "batchSize": 100,
                            "schedule": {"scheduleTimeline": "None"}}}""",
                List.of(START_NODE, setDescription, END_NODE),
                straightEdges)),
        Arguments.of(
            "no-op trigger",
            "noOpWorkflow",
            workflowJson(
                "No-Op Workflow",
                "{\"type\": \"noOp\"}",
                List.of(START_NODE, END_NODE),
                List.of(edgeJson("start", "end")))),
        Arguments.of(
            "API endpoint entities",
            "apiEndpointWorkflow",
            workflowJson(
                "API Endpoint Workflow",
                """
                {"type": "periodicBatchEntity",
                 "config": {"entityTypes": ["apiEndpoint"], "batchSize": 100,
                            "schedule": {"scheduleTimeline": "None"}}}""",
                List.of(START_NODE, END_NODE),
                List.of(edgeJson("start", "end")))),
        Arguments.of(
            "approval task on entity types without reviewers",
            "multiEntityEventBasedApprovalWorkflow",
            workflowJson(
                "Multi-Entity Event Based Approval Workflow",
                """
                {"type": "eventBasedEntity",
                 "config": {"entityTypes": ["table", "database", "dashboard"],
                            "events": ["Created", "Updated"]}}""",
                approvalNodes,
                approvalEdges)),
        Arguments.of(
            "approval task on entity types with and without reviewers",
            "mixedEntityApprovalWorkflow",
            workflowJson(
                "Mixed Entity Approval Workflow",
                """
                {"type": "eventBasedEntity",
                 "config": {"entityTypes": ["table", "glossaryTerm"],
                            "events": ["Created", "Updated"]}}""",
                approvalNodes,
                approvalEdges)));
  }

  /**
   * #28433: Verify the checkEntityAttributesTask evaluates {@code assetsCount > 0} as true for a
   * DataProduct that has at least one asset, and {@code outputPortsCount > 0} as true for one that
   * has output ports.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"assetsCount", "outputPortsCount"})
  void test_CheckEntityAttributes_DataProductAssetCount(String countField, TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);
    boolean countsOutputPorts = "outputPortsCount".equals(countField);

    Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("dpac_domain_" + countField))
                    .withDescription("Domain for " + countField + " test")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE));

    DataProduct dataProduct =
        client
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(ns.prefix("dp_counted_" + countField))
                    .withDescription("DP counted by " + countField)
                    .withDomains(List.of(domain.getFullyQualifiedName())));

    // Create a table in the same domain and add it as an asset, then as an output port
    CreateDatabaseService createSvc =
        createDatabaseServiceRequest(ns.prefix("dpac_svc_" + countField));
    createSvc.withDomains(List.of(domain.getFullyQualifiedName()));
    DatabaseService service = client.databaseServices().create(createSvc);
    Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("dpac_db_" + countField))
                    .withDescription("DB")
                    .withService(service.getFullyQualifiedName())
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    DatabaseSchema schema =
        client
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("dpac_schema_" + countField))
                    .withDescription("Schema")
                    .withDatabase(database.getFullyQualifiedName()));
    Table table =
        client
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("dpac_table_" + countField))
                    .withDescription("Table for " + countField)
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(
                            new Column()
                                .withName("id")
                                .withDataType(ColumnDataType.INT)
                                .withDescription("Primary key"))));
    BulkAssets bulkAssets = new BulkAssets().withAssets(List.of(table.getEntityReference()));
    client.dataProducts().bulkAddAssets(dataProduct.getFullyQualifiedName(), bulkAssets);
    if (countsOutputPorts) {
      client.dataProducts().bulkAddOutputPorts(dataProduct.getFullyQualifiedName(), bulkAssets);
    }

    // The workflow is created AFTER the DP has its asset or output port, so the Updated event
    // fired below evaluates against a count of 1.
    String workflowName = "dpCountWF_" + ns.uniqueShortId();
    String workflowJson =
        String.format(
            """
        {
          "name": "%s",
          "displayName": "DP Count Check",
          "description": "Tests %s enrichment on DataProduct",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "entityTypes": ["dataProduct"],
              "events": ["Updated"],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "start"},
            {
              "type": "automatedTask",
              "subType": "checkEntityAttributesTask",
              "name": "checkCount",
              "displayName": "Check Count > 0",
              "config": {"rules": "{\\">\\":[{\\"var\\":\\"%s\\"},0]}"},
              "input": ["relatedEntity"],
              "inputNamespaceMap": {"relatedEntity": "global"},
              "output": ["result"],
              "branches": ["true", "false"]
            },
            {"type": "endEvent", "subType": "endEvent", "name": "endTrue"},
            {"type": "endEvent", "subType": "endEvent", "name": "endFalse"}
          ],
          "edges": [
            {"from": "start", "to": "checkCount"},
            {"from": "checkCount", "to": "endTrue", "condition": "true"},
            {"from": "checkCount", "to": "endFalse", "condition": "false"}
          ],
          "config": {"storeStageStatus": true}
        }
        """,
            workflowName,
            countField,
            ownEntitiesFilterJson(Entity.DATA_PRODUCT, dataProduct.getFullyQualifiedName()),
            countField);

    Map<String, Object> workflowRequest = MAPPER.readValue(workflowJson, Map.class);
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflowRequest, RequestOptions.builder().build());
    assertNotNull(response);

    try {
      waitForWorkflowDeployment(client, workflowName);

      // Fire the Updated event on the DP to run the workflow
      JsonNode dpPatch =
          MAPPER.readTree(
              "[{\"op\":\"replace\",\"path\":\"/description\","
                  + "\"value\":\"DP updated to fire workflow\"}]");
      client.dataProducts().patch(dataProduct.getId(), dpPatch);

      // Wait for the workflow run and verify the checkCount node evaluated true
      awaitStageResultTrue(client, workflowName, "checkCount_result");
    } finally {
      safeDeleteWorkflow(client, workflowName);
    }
  }

  /**
   * Polls until the given workflow has at least one instance whose recorded stage carries {@code
   * <nodeName>_result = true} (written by the node's stage listeners when storeStageStatus=true).
   */
  /**
   * An event trigger filter that admits only the entities of {@code entityType} whose fully
   * qualified name contains {@code ownName}. The filter excludes the entities it is true for, so an
   * entity another test creates or edits never starts the workflow.
   */
  private static Map<String, String> ownEntitiesFilter(String entityType, String ownName) {
    return Map.of(
        entityType,
        JsonUtils.pojoToJson(
            Map.of("!", Map.of("in", List.of(ownName, Map.of("var", "fullyQualifiedName"))))));
  }

  private static String ownEntitiesFilterJson(String entityType, String ownName) {
    return JsonUtils.pojoToJson(ownEntitiesFilter(entityType, ownName));
  }

  private void awaitStageResultTrue(
      OpenMetadataClient client, String workflowDefinitionName, String resultKey) {
    await()
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(3))
        .untilAsserted(
            () -> {
              String instancesPath =
                  "/v1/governance/workflowInstances?workflowDefinitionName="
                      + workflowDefinitionName
                      + "&startTs=0&endTs="
                      + System.currentTimeMillis()
                      + "&limit=100";
              String instancesJson =
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET, instancesPath, null, RequestOptions.builder().build());
              JsonNode instances = MAPPER.readTree(instancesJson).path("data");
              assertTrue(instances.size() > 0, "Workflow should have at least one instance");
              assertTrue(
                  anyInstanceStageHasTrueResult(
                      client, workflowDefinitionName, instances, resultKey),
                  "At least one workflow instance should have a stage with " + resultKey + "=true");
            });
  }

  private boolean anyInstanceStageHasTrueResult(
      OpenMetadataClient client,
      String workflowDefinitionName,
      JsonNode instances,
      String resultKey)
      throws Exception {
    boolean found = false;
    for (JsonNode instance : instances) {
      String instanceId = instance.path("id").asText(null);
      if (instanceId == null) {
        continue;
      }
      String statesPath =
          "/v1/governance/workflowInstanceStates/"
              + workflowDefinitionName
              + "/"
              + instanceId
              + "?startTs=0&endTs="
              + System.currentTimeMillis()
              + "&limit=100";
      String statesJson =
          client
              .getHttpClient()
              .executeForString(HttpMethod.GET, statesPath, null, RequestOptions.builder().build());
      for (JsonNode state : MAPPER.readTree(statesJson).path("data")) {
        if (state.path("stage").path("variables").path(resultKey).asBoolean(false)) {
          found = true;
        }
      }
    }
    return found;
  }

  private void safeDeleteWorkflow(OpenMetadataClient client, String workflowName) {
    try {
      WorkflowDefinition wd = client.workflowDefinitions().getByName(workflowName, null);

      waitForWorkflowIdle(wd.getFullyQualifiedName());

      // Force delete with hardDelete=true and recursive=true to clean up properly
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              String deletePath =
                  BASE_PATH + "/name/" + workflowName + "?hardDelete=true&recursive=true";
              client
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.DELETE, deletePath, null, RequestOptions.builder().build());
            } catch (Exception e) {
              throw new RuntimeException("Failed to force delete workflow", e);
            }
          },
          "force-delete-workflow-" + workflowName);

      // Wait for deletion to complete using retry mechanism
      await()
          .atMost(Duration.ofSeconds(10))
          .pollInterval(Duration.ofSeconds(1))
          .ignoreExceptions()
          .until(
              () -> {
                try {
                  client.workflowDefinitions().getByName(workflowName, null);
                  return false; // Still exists
                } catch (Exception e) {
                  return true; // Deleted successfully
                }
              });

      LOG.debug("Successfully force deleted workflow: {}", workflowName);
    } catch (Exception e) {
      LOG.warn("Error while force deleting workflow {}: {}", workflowName, e.getMessage());
      // Try alternative cleanup with retry
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              String deletePath =
                  BASE_PATH + "/name/" + workflowName + "?hardDelete=true&recursive=true";
              client
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.DELETE, deletePath, null, RequestOptions.builder().build());
            } catch (Exception fallbackError) {
              throw new RuntimeException("Failed fallback cleanup for workflow", fallbackError);
            }
          },
          "fallback-delete-workflow-" + workflowName);
    }
  }

  /**
   * Waits until any async-after jobs left by PeriodicBatchEntityTrigger's fetch task have been
   * picked up and executed. These jobs are ephemeral (complete in &lt;100ms) but if the deployment
   * is deleted while one is in flight the Flowable job executor NPEs when it tries to resolve the
   * process definition. Returns immediately for event-based workflows that have no
   * "&lt;name&gt;Trigger%" process definitions deployed, or for periodic-batch workflows whose
   * trigger PDs currently have no pending jobs.
   */
  private void waitForWorkflowIdle(String workflowFqn) {
    RepositoryService repositoryService = WorkflowHandler.getInstance().getRepositoryService();
    String triggerWorkflowId = TriggerFactory.getTriggerWorkflowId(workflowFqn);
    List<ProcessDefinition> triggerPDs =
        repositoryService
            .createProcessDefinitionQuery()
            .processDefinitionKeyLike(triggerWorkflowId + "%")
            .list()
            .stream()
            .filter(pd -> pd.getKey() != null && pd.getKey().startsWith(triggerWorkflowId))
            .toList();
    if (triggerPDs.isEmpty()) {
      return;
    }
    ManagementService managementService = WorkflowHandler.getInstance().getManagementService();
    List<String> triggerPDIds = triggerPDs.stream().map(ProcessDefinition::getId).toList();
    try {
      await("async-after jobs for " + workflowFqn + " trigger PDs to drain")
          .atMost(Duration.ofSeconds(10))
          .pollInterval(Duration.ofMillis(100))
          .pollDelay(Duration.ZERO)
          .ignoreExceptions()
          .until(
              () ->
                  triggerPDIds.stream()
                      .allMatch(
                          pdId ->
                              managementService.createJobQuery().processDefinitionId(pdId).count()
                                  == 0));
    } catch (ConditionTimeoutException timeout) {
      LOG.warn("waitForWorkflowIdle({}) timed out after 10s; proceeding with delete", workflowFqn);
    }
  }

  /** A main workflow held at an owner-assigned approval task; {@code %s} names the task node. */
  private static final String TAG_APPROVAL_NODES_AND_EDGES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "%1$s",
          "displayName": "Approve Tag",
          "type": "userTask",
          "subType": "userApprovalTask",
          "config": {
            "assignees": {"addReviewers": false, "addOwners": true, "candidates": []},
            "approvalThreshold": 1,
            "rejectionThreshold": 1,
            "stageId": "review",
            "stageDisplayName": "Review",
            "taskStatus": "Open",
            "transitionMetadata": [
              {"id": "approve", "label": "Approve", "targetStageId": "approved", "targetTaskStatus": "Approved", "resolutionType": "Approved", "formRef": "approve", "requiresComment": false},
              {"id": "reject", "label": "Reject", "targetStageId": "rejected", "targetTaskStatus": "Rejected", "resolutionType": "Rejected", "formRef": "reject", "requiresComment": true}
            ]
          },
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {"name": "endApproved", "displayName": "End Approved", "type": "endEvent", "subType": "endEvent"},
        {"name": "endRejected", "displayName": "End Rejected", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "%1$s"},
        {"from": "%1$s", "to": "endApproved", "condition": "approve"},
        {"from": "%1$s", "to": "endRejected", "condition": "reject"}
      ]""";

  /** An approval task ahead of a batch sink: the approval would wait on one tag of the batch. */
  private static final String APPROVAL_BEFORE_BATCH_SINK_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "ApproveTag",
          "displayName": "Approve Tag",
          "type": "userTask",
          "subType": "userApprovalTask",
          "config": {
            "assignees": {"addReviewers": false, "addOwners": true, "candidates": []},
            "approvalThreshold": 1,
            "rejectionThreshold": 1,
            "stageId": "review",
            "stageDisplayName": "Review",
            "taskStatus": "Open",
            "transitionMetadata": [
              {"id": "approve", "label": "Approve", "targetStageId": "approved", "targetTaskStatus": "Approved", "resolutionType": "Approved", "formRef": "approve", "requiresComment": false},
              {"id": "reject", "label": "Reject", "targetStageId": "rejected", "targetTaskStatus": "Rejected", "resolutionType": "Rejected", "formRef": "reject", "requiresComment": true}
            ]
          },
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "approvedSink",
          "displayName": "Approved Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%1$s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": true
          }
        },
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"},
        {"name": "endRejected", "displayName": "End Rejected", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "ApproveTag"},
        {"from": "ApproveTag", "to": "approvedSink", "condition": "approve"},
        {"from": "ApproveTag", "to": "endRejected", "condition": "reject"},
        {"from": "approvedSink", "to": "end"}
      ]"""
          .formatted(BLOCKING_SINK_TYPE);

  private static final String GOLD_BRANCH_DESCRIPTION = "Took the gold branch";
  private static final String SILVER_BRANCH_DESCRIPTION = "Took the silver branch";
  private static final String NO_BRANCH_DESCRIPTION = "Took no branch";

  /**
   * Two checks whose true and false edges both continue, with no sink: gold tables, then silver
   * tables, and every other table each get their own description.
   */
  private static final String BRANCHING_CHECK_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "isGold",
          "displayName": "Is Gold",
          "type": "automatedTask",
          "subType": "checkEntityAttributesTask",
          "config": {"rules": "{\\"in\\":[\\"gold\\",{\\"var\\":\\"name\\"}]}"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "isSilver",
          "displayName": "Is Silver",
          "type": "automatedTask",
          "subType": "checkEntityAttributesTask",
          "config": {"rules": "{\\"in\\":[\\"silver\\",{\\"var\\":\\"name\\"}]}"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "setGold",
          "displayName": "Set Gold",
          "type": "automatedTask",
          "subType": "setEntityAttributeTask",
          "config": {"fieldName": "description", "fieldValue": "%1$s"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "setSilver",
          "displayName": "Set Silver",
          "type": "automatedTask",
          "subType": "setEntityAttributeTask",
          "config": {"fieldName": "description", "fieldValue": "%2$s"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "setNone",
          "displayName": "Set None",
          "type": "automatedTask",
          "subType": "setEntityAttributeTask",
          "config": {"fieldName": "description", "fieldValue": "%3$s"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {"name": "goldEnd", "displayName": "Gold End", "type": "endEvent", "subType": "endEvent"},
        {"name": "silverEnd", "displayName": "Silver End", "type": "endEvent", "subType": "endEvent"},
        {"name": "noneEnd", "displayName": "None End", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "isGold"},
        {"from": "isGold", "to": "setGold", "condition": "true"},
        {"from": "isGold", "to": "isSilver", "condition": "false"},
        {"from": "isSilver", "to": "setSilver", "condition": "true"},
        {"from": "isSilver", "to": "setNone", "condition": "false"},
        {"from": "setGold", "to": "goldEnd"},
        {"from": "setSilver", "to": "silverEnd"},
        {"from": "setNone", "to": "noneEnd"}
      ]"""
          .formatted(GOLD_BRANCH_DESCRIPTION, SILVER_BRANCH_DESCRIPTION, NO_BRANCH_DESCRIPTION);

  private static final String BATCH_APPROVED_DESCRIPTION = "Approved in a batch approval";
  private static final String BATCH_REJECTED_DESCRIPTION = "Rejected in a batch approval";

  /** One approval node whose decisions both continue, each to its own setter. */
  /** An approval whose items go to admin, then a description per outcome. */
  private static final String BATCH_APPROVAL_NODES_TEMPLATE =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "review",
          "displayName": "Review",
          "type": "userTask",
          "subType": "userApprovalTask",
          "config": {"assignees": %3$s},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "setApproved",
          "displayName": "Set Approved",
          "type": "automatedTask",
          "subType": "setEntityAttributeTask",
          "config": {"fieldName": "description", "fieldValue": "%1$s"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "setRejected",
          "displayName": "Set Rejected",
          "type": "automatedTask",
          "subType": "setEntityAttributeTask",
          "config": {"fieldName": "description", "fieldValue": "%2$s"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {"name": "approvedEnd", "displayName": "Approved", "type": "endEvent", "subType": "endEvent"},
        {"name": "rejectedEnd", "displayName": "Rejected", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "review"},
        {"from": "review", "to": "setApproved", "condition": "approve"},
        {"from": "review", "to": "setRejected", "condition": "reject"},
        {"from": "setApproved", "to": "approvedEnd"},
        {"from": "setRejected", "to": "rejectedEnd"}
      ]""";

  /** An approval whose items go to user1 alone; admins may decide them too. */
  private static String batchApprovalNodes() {
    return BATCH_APPROVAL_NODES_TEMPLATE.formatted(
        BATCH_APPROVED_DESCRIPTION,
        BATCH_REJECTED_DESCRIPTION,
        "{\"addReviewers\": false, \"candidates\": [%s]}"
            .formatted(JsonUtils.pojoToJson(SharedEntities.get().USER1_REF)));
  }

  /** The approval of {@link #batchApprovalNodes()} with no one to assign its items to. */
  private static final String UNASSIGNED_BATCH_APPROVAL_NODES =
      BATCH_APPROVAL_NODES_TEMPLATE.formatted(
          BATCH_APPROVED_DESCRIPTION, BATCH_REJECTED_DESCRIPTION, "{\"addReviewers\": false}");

  /** Well past the terminate delete's bound, well short of MySQL's default 50 s lock wait. */
  private static final Duration MAX_TERMINATE_WAIT = Duration.ofSeconds(25);

  /** {@link #EVENT_TAG_WORKFLOW} with its run's stages recorded as workflowInstanceStates. */
  private static final String STAGE_RECORDING_EVENT_TAG_WORKFLOW =
      EVENT_TAG_WORKFLOW.replace("\"storeStageStatus\": false", "\"storeStageStatus\": true");

  /** A daily periodic batch over tags that does nothing; takes the name. */
  private static final String DAILY_TAG_WORKFLOW =
      """
      {
        "name": "%s",
        "displayName": "Daily Workflow",
        "description": "A daily periodic batch",
        "trigger": {
          "type": "periodicBatchEntity",
          "config": {
            "entityTypes": ["tag"],
            "schedule": {"scheduleTimeline": "Daily"},
            "batchSize": 10,
            "filters": "{}"
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
          {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [{"from": "start", "to": "end"}],
        "config": {"storeStageStatus": false}
      }
      """;

  private static Set<String> latestTriggerDefinitionIds(String workflowName) {
    return WorkflowHandler.getInstance()
        .getRepositoryService()
        .createProcessDefinitionQuery()
        .processDefinitionKeyLike(TriggerFactory.getTriggerWorkflowId(workflowName) + "%")
        .latestVersion()
        .list()
        .stream()
        .map(ProcessDefinition::getId)
        .collect(Collectors.toSet());
  }

  /**
   * Holds row locks on the execution rows of the given process instances in an open transaction,
   * as a job executing on another server holds them, until closed. The hold is bounded so a failed
   * test never keeps the rows locked.
   */
  private static final class ExecutionRowLock implements AutoCloseable {
    private static final String LOCK_EXECUTIONS_SQL =
        "SELECT ID_ FROM ACT_RU_EXECUTION WHERE PROC_INST_ID_ IN (<ids>) FOR UPDATE";
    private static final Duration MAX_HOLD = Duration.ofMinutes(2);
    private final CountDownLatch locked = new CountDownLatch(1);
    private final CountDownLatch released = new CountDownLatch(1);
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Future<Void> holder;

    private ExecutionRowLock(List<String> processInstanceIds) {
      holder =
          executor.submit(
              () -> {
                Entity.getJdbi()
                    .useTransaction(
                        handle -> {
                          handle
                              .createQuery(LOCK_EXECUTIONS_SQL)
                              .bindList("ids", processInstanceIds)
                              .mapTo(String.class)
                              .list();
                          locked.countDown();
                          released.await(MAX_HOLD.toMillis(), TimeUnit.MILLISECONDS);
                        });
                return null;
              });
    }

    static ExecutionRowLock hold(List<String> processInstanceIds) throws InterruptedException {
      ExecutionRowLock lock = new ExecutionRowLock(processInstanceIds);
      assertTrue(lock.locked.await(30, TimeUnit.SECONDS), "the execution rows are locked");
      return lock;
    }

    @Override
    public void close() throws Exception {
      released.countDown();
      try {
        holder.get(1, TimeUnit.MINUTES);
      } finally {
        executor.shutdownNow();
      }
    }
  }

  /**
   * A finishing async job clears its process-instance lock without checking the owner, and the job
   * that opens the approval task can still be committing when the task becomes visible, so a lock
   * planted before it finishes is wiped.
   */
  private void awaitNoAsyncJobs(List<String> processInstanceIds) {
    ManagementService managementService = WorkflowHandler.getInstance().getManagementService();
    await("no async job left on %s".formatted(processInstanceIds))
        .atMost(Duration.ofMinutes(1))
        .pollInterval(Duration.ofMillis(250))
        .until(
            () ->
                processInstanceIds.stream()
                    .allMatch(
                        id ->
                            managementService.createJobQuery().processInstanceId(id).count() == 0));
  }

  /** The exclusive-job lock a server that died mid-run leaves on its process instances. */
  private static final String LOCK_PROCESS_INSTANCE_SQL =
      "UPDATE ACT_RU_EXECUTION SET LOCK_OWNER_ = :owner, LOCK_TIME_ = :until WHERE ID_ = :id";

  private static final String PROCESS_INSTANCE_LOCK_OWNER_SQL =
      "SELECT LOCK_OWNER_ FROM ACT_RU_EXECUTION WHERE ID_ = :id";

  /** Applies the exclusive-job process-instance lock the async executor takes before a job. */
  private void lockProcessInstances(List<String> processInstanceIds, String lockOwner) {
    Timestamp lockedUntil = Timestamp.from(Instant.now().plus(Duration.ofDays(15)));
    Entity.getJdbi()
        .useHandle(
            handle ->
                processInstanceIds.forEach(
                    id ->
                        handle
                            .createUpdate(LOCK_PROCESS_INSTANCE_SQL)
                            .bind("owner", lockOwner)
                            .bind("until", lockedUntil)
                            .bind("id", id)
                            .execute()));
  }

  private List<String> processInstanceLockOwners(List<String> processInstanceIds) {
    return Entity.getJdbi()
        .withHandle(
            handle ->
                processInstanceIds.stream()
                    .map(
                        id ->
                            handle
                                .createQuery(PROCESS_INSTANCE_LOCK_OWNER_SQL)
                                .bind("id", id)
                                .mapTo(String.class)
                                .findOne()
                                .orElse(null))
                    .toList());
  }

  private String workflowInstanceStatus(
      OpenMetadataClient client, String workflowName, String workflowInstanceId) throws Exception {
    return workflowInstance(client, workflowName, workflowInstanceId).path("status").asText();
  }

  @Test
  void test_DataCompletenessWorkflow_SDK(TestNamespace ns, TestInfo test) throws Exception {
    LOG.info("Starting test_DataCompletenessWorkflow_SDK");

    // Step 1: Gold certifications are allowed
    assertGoldCertificationIsAllowed();

    // Step 2: Create test entities using SDK clients - LOCAL VARIABLES
    TestEntities entities = createTestEntities_SDK(ns, test);

    // Step 3: Create DataCompleteness workflow using SDK
    createDataCompletenessWorkflow_SDK(entities.databaseSchema);

    // Step 4: Trigger the workflow using SDK
    triggerWorkflow_SDK(ns, entities.testTables);

    // Step 5: Wait for workflow to process and verify results
    verifyTableCertifications_SDK(entities.testTables);

    // Step 6: Delete the workflow safely
    safeDeleteWorkflow(SdkClients.adminClient(), "DataCompletenessWorkflow");

    LOG.info("test_DataCompletenessWorkflow_SDK completed successfully");
  }

  /**
   * A periodic batch acts on exactly the entities its search filters select: one row per batch.
   * Each row's filters also name entities only this test created, so a batch never reaches
   * another test's entities. A row may run the batch again after an update of its definition.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "tables and dashboards matched by search filters",
        "ML models with a description get a tier",
        "databases and glossaries, then databases only",
        "API endpoints matched by their description"
      })
  void test_MultiEntityPeriodicQueryWithFilters(String batch, TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = "periodicQuery" + ns.uniqueShortId();
    List<BatchRun> runs =
        switch (batch) {
          case "tables and dashboards matched by search filters" -> tablesAndDashboards(
              ns, workflowName);
          case "ML models with a description get a tier" -> mlModelsGetATier(ns, workflowName);
          case "databases and glossaries, then databases only" -> databasesAndGlossaries(
              ns, workflowName);
          case "API endpoints matched by their description" -> apiEndpointsByDescription(
              ns, workflowName);
          default -> throw new IllegalArgumentException("No batch named " + batch);
        };

    HttpMethod method = HttpMethod.POST;
    for (BatchRun run : runs) {
      JsonNode stored =
          MAPPER.readTree(
              executeWorkflowRequest(
                  client,
                  method,
                  BASE_PATH,
                  MAPPER.readValue(run.workflowJson(), CreateWorkflowDefinition.class)));
      assertTrue(stored.has("id"));
      trackWorkflowFromJson(stored);
      waitForWorkflowDeployment(client, workflowName);
      client.workflowDefinitions().trigger(workflowName);
      await()
          .atMost(run.timeout())
          .pollInterval(Duration.ofSeconds(2))
          .pollDelay(Duration.ofSeconds(1))
          .untilAsserted(
              () -> {
                for (BatchExpectation expectation : run.expectations()) {
                  assertEquals(
                      expectation.expected(), expectation.actual().call(), expectation.what());
                }
              });
      method = HttpMethod.PUT;
    }
    waitForWorkflowIdle(workflowName);
  }

  /** One run of a periodic batch and the values it must leave on the entities it covers. */
  private record BatchRun(
      String workflowJson, Duration timeout, List<BatchExpectation> expectations) {}

  private record BatchExpectation(String what, Callable<Object> actual, Object expected) {}

  private static final String PERIODIC_QUERY_WORKFLOW =
      """
      {
        "name": "%s",
        "displayName": "%s",
        "description": "Custom workflow created with Workflow Builder",
        "trigger": {
          "type": "periodicBatchEntity",
          "config": {
            "entityTypes": %s,
            "schedule": {"scheduleTimeline": "None"},
            "batchSize": 100,
            "filters": %s
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": %s,
        "edges": %s,
        "config": {"storeStageStatus": %s}
      }
      """;

  private static final String START_THEN_END_NODES =
      """
      [{"type": "startEvent", "subType": "startEvent", "name": "start", "displayName": "Start"},
       %s,
       {"type": "endEvent", "subType": "endEvent", "name": "end", "displayName": "End"}]""";

  private static String setDescriptionThenEnd(String nodeName, String description) {
    String setDescription =
        """
        {"type": "automatedTask", "subType": "setEntityAttributeTask", "name": "%s",
         "displayName": "Set Entity Attribute",
         "config": {"fieldName": "description", "fieldValue": "%s"},
         "input": ["relatedEntity", "updatedBy"],
         "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"},
         "output": []}"""
            .formatted(nodeName, description);
    return START_THEN_END_NODES.formatted(setDescription);
  }

  private static String straightEdges(String nodeName) {
    return "[%s, %s]".formatted(edgeJson("start", nodeName), edgeJson(nodeName, "end"));
  }

  /** A search filter that keeps only the entities with these ids. */
  private static String idFilter(List<UUID> ids) {
    List<String> idValues = ids.stream().map(UUID::toString).toList();
    return JsonUtils.pojoToJson(
        Map.of(
            "query",
            Map.of(
                "bool",
                Map.of("filter", List.of(Map.of("terms", Map.of("id.keyword", idValues)))))));
  }

  private List<BatchRun> tablesAndDashboards(TestNamespace ns, String workflowName)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    CreateDatabaseService createDbService =
        new CreateDatabaseService()
            .withName(ns.prefix("mysql_service"))
            .withServiceType(CreateDatabaseService.DatabaseServiceType.Mysql)
            .withConnection(
                new DatabaseConnection()
                    .withConfig(
                        new MysqlConnection()
                            .withHostPort("localhost:3306")
                            .withUsername("test")
                            .withAuthType(new basicAuth().withPassword("test"))));
    DatabaseService dbService = client.databaseServices().create(createDbService);
    Database db =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("test_db"))
                    .withService(dbService.getFullyQualifiedName()));

    // The filters match a schema displayName and a chart name only this test uses. The index
    // lowercases the schema displayName keyword.
    String filteredSchemaDisplayName = ns.prefix("posts_db").toLowerCase(Locale.ROOT);
    String filteredChartName = ns.prefix("chart_1");
    DatabaseSchema dbSchema =
        client
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName("posts_db")
                    .withDatabase(db.getFullyQualifiedName())
                    .withDisplayName(filteredSchemaDisplayName));
    Table table1 = createTwoColumnTable("table1_filtered", dbSchema, "table1");
    DatabaseSchema otherSchema =
        client
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName("other_db")
                    .withDatabase(db.getFullyQualifiedName())
                    .withDisplayName("other_db"));
    Table table2 = createTwoColumnTable("table2_not_filtered", otherSchema, "table2");

    DashboardService dashboardService =
        client
            .dashboardServices()
            .create(
                new CreateDashboardService()
                    .withName(ns.prefix("dashboard_service"))
                    .withServiceType(CreateDashboardDataModel.DashboardServiceType.Superset));
    Chart chart1 =
        client
            .charts()
            .create(
                new CreateChart()
                    .withName(filteredChartName)
                    .withService(dashboardService.getFullyQualifiedName()));
    Dashboard dashboard1 =
        client
            .dashboards()
            .create(
                new CreateDashboard()
                    .withName("dashboard1_filtered")
                    .withService(dashboardService.getFullyQualifiedName())
                    .withDescription("Initial description for dashboard1")
                    .withCharts(List.of(chart1.getFullyQualifiedName())));
    Chart chart2 =
        client
            .charts()
            .create(
                new CreateChart()
                    .withName("chart_2")
                    .withService(dashboardService.getFullyQualifiedName()));
    Dashboard dashboard2 =
        client
            .dashboards()
            .create(
                new CreateDashboard()
                    .withName("dashboard2_not_filtered")
                    .withService(dashboardService.getFullyQualifiedName())
                    .withDescription("Initial description for dashboard2")
                    .withCharts(List.of(chart2.getFullyQualifiedName())));

    String filters =
        JsonUtils.pojoToJson(
            Map.of(
                "table",
                """
                {"query":{"bool":{"must":[{"bool":{"must":[{"term":{"databaseSchema.displayName.keyword":"%s"}}]}},{"bool":{"must":[{"term":{"entityType":"table"}}]}}]}}}"""
                    .formatted(filteredSchemaDisplayName),
                "dashboard",
                """
                {"query":{"bool":{"filter":[{"term":{"entityType":"dashboard"}},{"term":{"charts.name.keyword":"%s"}}]}}}"""
                    .formatted(filteredChartName)));
    String workflowJson =
        PERIODIC_QUERY_WORKFLOW.formatted(
            workflowName,
            "MultiEntityPeriodicQuery",
            "[\"table\", \"dashboard\"]",
            filters,
            setDescriptionThenEnd("SetEntityAttribute_2", "Multi Periodic Entity"),
            straightEdges("SetEntityAttribute_2"),
            false);
    return List.of(
        new BatchRun(
            workflowJson,
            Duration.ofSeconds(120),
            List.of(
                new BatchExpectation(
                    "table in the filtered schema",
                    () -> client.tables().get(table1.getId().toString()).getDescription(),
                    "Multi Periodic Entity"),
                new BatchExpectation(
                    "table in another schema",
                    () -> client.tables().get(table2.getId().toString()).getDescription(),
                    "Initial description for table2"),
                new BatchExpectation(
                    "dashboard with the filtered chart",
                    () -> client.dashboards().get(dashboard1.getId().toString()).getDescription(),
                    "Multi Periodic Entity"),
                new BatchExpectation(
                    "dashboard without it",
                    () -> client.dashboards().get(dashboard2.getId().toString()).getDescription(),
                    "Initial description for dashboard2"))));
  }

  private static Table createTwoColumnTable(String name, DatabaseSchema schema, String label) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withDescription("Initial description for " + label)
                .withColumns(
                    List.of(
                        new Column().withName("col1").withDataType(ColumnDataType.STRING),
                        new Column().withName("col2").withDataType(ColumnDataType.INT))));
  }

  private List<BatchRun> mlModelsGetATier(TestNamespace ns, String workflowName) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    // Tier.Tier1 is seeded and server-wide: read it, never create it.
    assertNotNull(SdkClients.adminClient().tags().getByName("Tier.Tier1"));
    MlModelService mlModelService = MlModelServiceTestFactory.createMlflow(ns);
    MlModel mlModel =
        client
            .mlModels()
            .create(
                new CreateMlModel()
                    .withName(ns.prefix("ml_model"))
                    .withService(mlModelService.getFullyQualifiedName())
                    .withAlgorithm("Random Forest")
                    .withDescription(
                        "This is a test ML model with a description for tier assignment"));
    waitForEntityIndexedInSearch(client, "mlmodel_search_index", mlModel.getFullyQualifiedName());

    String checkThenSetTier =
        """
        [{"type": "startEvent", "subType": "startEvent", "name": "start", "displayName": "start"},
         {"type": "automatedTask", "subType": "checkEntityAttributesTask",
          "name": "checkDescriptionNotNull", "displayName": "Check Description is not null",
          "config": {"rules": "{\\"!!\\":{\\"var\\":\\"description\\"}}"},
          "input": ["relatedEntity"], "inputNamespaceMap": {"relatedEntity": "global"},
          "output": ["result"], "branches": ["true", "false"]},
         {"type": "endEvent", "subType": "endEvent", "name": "endNoTier", "displayName": "endNoTier"},
         {"type": "endEvent", "subType": "endEvent", "name": "endTierSet", "displayName": "endTierSet"},
         {"type": "automatedTask", "subType": "setEntityAttributeTask", "name": "setTier",
          "displayName": "Set Tier 1", "config": {"fieldName": "tags", "fieldValue": "Tier.Tier1"},
          "input": ["relatedEntity", "updatedBy"],
          "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"}, "output": []}]""";
    String edges =
        "[%s, %s, %s, %s]"
            .formatted(
                edgeJson("start", "checkDescriptionNotNull"),
                edgeJson("checkDescriptionNotNull", "endNoTier", "false"),
                edgeJson("checkDescriptionNotNull", "setTier", "true"),
                edgeJson("setTier", "endTierSet"));
    String workflowJson =
        PERIODIC_QUERY_WORKFLOW.formatted(
            workflowName,
            "setTierTask",
            "[\"mlmodel\"]",
            JsonUtils.pojoToJson(Map.of("mlmodel", idFilter(List.of(mlModel.getId())))),
            checkThenSetTier,
            edges,
            false);
    return List.of(
        new BatchRun(
            workflowJson,
            Duration.ofSeconds(180),
            List.of(
                new BatchExpectation(
                    "ML model has Tier.Tier1",
                    () ->
                        listOrEmpty(
                                client.mlModels().get(mlModel.getId().toString(), "tags").getTags())
                            .stream()
                            .anyMatch(tag -> "Tier.Tier1".equals(tag.getTagFQN())),
                    true))));
  }

  private List<BatchRun> databasesAndGlossaries(TestNamespace ns, String workflowName)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseService service1 =
        ns.trackRoot(
            Entity.DATABASE_SERVICE,
            client
                .databaseServices()
                .create(createDatabaseServiceRequest(ns.prefix("entityfilter_service1"))));
    Database database1 =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("entityfilter_db1"))
                    .withDescription("Initial description for first database")
                    .withService(service1.getFullyQualifiedName()));
    DatabaseService service2 =
        ns.trackRoot(
            Entity.DATABASE_SERVICE,
            client
                .databaseServices()
                .create(createDatabaseServiceRequest(ns.prefix("entityfilter_service2"))));
    Database database2 =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("entityfilter_db2"))
                    .withDescription("Initial description for second database")
                    .withService(service2.getFullyQualifiedName()));
    Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            client
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(ns.prefix("entityfilter_glossary"))
                        .withDescription("Initial description for test glossary")));
    waitForEntityIndexedInSearch(
        client, "database_search_index", database1.getFullyQualifiedName());
    waitForEntityIndexedInSearch(
        client, "database_search_index", database2.getFullyQualifiedName());
    waitForEntityIndexedInSearch(client, "glossary_search_index", glossary.getFullyQualifiedName());

    String ownDatabases = idFilter(List.of(database1.getId(), database2.getId()));
    String ownGlossary = idFilter(List.of(glossary.getId()));
    String multiEntity = "Updated by multi-entity workflow";
    String databaseOnly = "Updated by single-entity workflow - database only";
    Callable<Object> database1Description =
        () -> client.databases().get(database1.getId().toString(), null).getDescription();
    Callable<Object> database2Description =
        () -> client.databases().get(database2.getId().toString(), null).getDescription();
    Callable<Object> glossaryDescription =
        () -> client.glossaries().get(glossary.getId().toString(), null).getDescription();
    return List.of(
        new BatchRun(
            PERIODIC_QUERY_WORKFLOW.formatted(
                workflowName,
                "Entity Filter Workflow",
                "[\"database\", \"glossary\"]",
                JsonUtils.pojoToJson(Map.of("database", ownDatabases, "glossary", ownGlossary)),
                setDescriptionThenEnd("updateDescription", multiEntity),
                straightEdges("updateDescription"),
                false),
            Duration.ofSeconds(60),
            List.of(
                new BatchExpectation("first database", database1Description, multiEntity),
                new BatchExpectation("second database", database2Description, multiEntity),
                new BatchExpectation("glossary", glossaryDescription, multiEntity))),
        new BatchRun(
            PERIODIC_QUERY_WORKFLOW.formatted(
                workflowName,
                "Single Entity Filter Workflow",
                "[\"database\"]",
                JsonUtils.pojoToJson(Map.of("database", ownDatabases)),
                setDescriptionThenEnd("updateDescription", databaseOnly),
                straightEdges("updateDescription"),
                false),
            Duration.ofMinutes(2),
            List.of(
                new BatchExpectation("first database", database1Description, databaseOnly),
                new BatchExpectation("second database", database2Description, databaseOnly),
                new BatchExpectation("glossary left out", glossaryDescription, multiEntity))));
  }

  private List<BatchRun> apiEndpointsByDescription(TestNamespace ns, String workflowName)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    ApiService apiService =
        client
            .apiServices()
            .create(
                new CreateApiService()
                    .withName(ns.prefix("test_api_service"))
                    .withServiceType(CreateApiService.ApiServiceType.Rest)
                    .withConnection(
                        new ApiConnection()
                            .withConfig(
                                new RestConnection()
                                    .withOpenAPISchemaConnection(
                                        new OpenAPISchemaURL()
                                            .withOpenAPISchemaURL(
                                                URI.create("http://localhost:8585"))))));
    APICollection apiCollection =
        client
            .apiCollections()
            .create(
                new CreateAPICollection()
                    .withName(ns.prefix("test_api_collection"))
                    .withService(apiService.getFullyQualifiedName())
                    .withDescription("API Collection for workflow testing"));
    APIEndpoint matching =
        client
            .apiEndpoints()
            .create(
                new CreateAPIEndpoint()
                    .withName(ns.prefix("test_endpoint_matching"))
                    .withApiCollection(apiCollection.getFullyQualifiedName())
                    .withRequestMethod(APIRequestMethod.GET)
                    .withEndpointURL(URI.create("https://localhost:8585/api/v1/test"))
                    .withDescription("workflow processing description"));
    APIEndpoint nonMatching =
        client
            .apiEndpoints()
            .create(
                new CreateAPIEndpoint()
                    .withName(ns.prefix("test_endpoint_non_matching"))
                    .withApiCollection(apiCollection.getFullyQualifiedName())
                    .withRequestMethod(APIRequestMethod.POST)
                    .withEndpointURL(URI.create("https://localhost:8585/api/v1/other"))
                    .withDescription("simple test description"));

    // The description match selects the endpoint; the collection keeps the batch to this test's.
    String filter =
        """
        {"query":{"bool":{"must":[{"match":{"description":"workflow"}},{"term":{"apiCollection.id":"%s"}}]}}}"""
            .formatted(apiCollection.getId());
    String processed = "Processed by workflow - API endpoint updated";
    return List.of(
        new BatchRun(
            PERIODIC_QUERY_WORKFLOW.formatted(
                workflowName,
                "API Endpoint Processing Workflow",
                "[\"apiEndpoint\"]",
                JsonUtils.pojoToJson(Map.of("apiEndpoint", filter)),
                setDescriptionThenEnd("UpdateDescription", processed),
                straightEdges("UpdateDescription"),
                true),
            Duration.ofSeconds(120),
            List.of(
                new BatchExpectation(
                    "endpoint whose description matches",
                    () -> client.apiEndpoints().get(matching.getId()).getDescription(),
                    processed),
                new BatchExpectation(
                    "endpoint whose description does not",
                    () -> client.apiEndpoints().get(nonMatching.getId()).getDescription(),
                    "simple test description"))));
  }

  @Test
  void test_EntitySpecificFiltering(TestNamespace ns) throws Exception {
    LOG.info("Starting test_EntitySpecificFiltering");
    OpenMetadataClient client = SdkClients.adminClient();

    // Ensure WorkflowEventConsumer subscription is active for event-based workflow
    assertWorkflowEventConsumerIsActive(client);

    String workflowName = "EntitySpecificFilterWorkflow" + ns.uniqueShortId();

    // Create test entities
    // 1. Create a Glossary and GlossaryTerms
    CreateGlossary createGlossary =
        new CreateGlossary()
            .withName(ns.prefix("test_filter_glossary").substring(0, 30))
            .withDisplayName("Test Filter Glossary")
            .withDescription("Glossary for testing entity-specific filters");
    Glossary glossary = client.glossaries().create(createGlossary);
    LOG.debug("Created glossary: {}", glossary.getName());

    // Trigger filter is an EXCLUSION filter: a matching JsonLogic tells the workflow to
    // NOT trigger for that entity. A term whose description contains "workflow" therefore
    // matches the filter and is EXCLUDED; a term without "workflow" in its description does
    // not match, so the workflow runs and rewrites its displayName.
    CreateGlossaryTerm createTermToMatch =
        new CreateGlossaryTerm()
            .withName("createTermToMatch")
            .withDisplayName("Excluded Term")
            .withDescription("This term description contains workflow so it is excluded")
            .withGlossary(glossary.getFullyQualifiedName());
    GlossaryTerm termToMatch = client.glossaryTerms().create(createTermToMatch);
    LOG.debug("Created glossary term that matches filter (excluded): {}", termToMatch.getName());

    CreateGlossaryTerm createTermNotToMatch =
        new CreateGlossaryTerm()
            .withName("createTermNotToMatch")
            .withDisplayName("Triggering Term")
            .withDescription("Simple description without the magic word")
            .withGlossary(glossary.getFullyQualifiedName());
    GlossaryTerm termNotToMatch = client.glossaryTerms().create(createTermNotToMatch);
    LOG.debug(
        "Created glossary term that does not match filter (triggers): {}",
        termNotToMatch.getName());

    // Ensure WorkflowEventConsumer is active
    assertWorkflowEventConsumerIsActive(client);

    // 2. Create Tables for testing
    // Create database service
    CreateDatabaseService createDbService =
        new CreateDatabaseService()
            .withName(ns.prefix("ttest_filter_db_service"))
            .withServiceType(DatabaseServiceType.Mysql)
            .withConnection(
                new DatabaseConnection()
                    .withConfig(
                        new MysqlConnection().withHostPort("localhost:3306").withUsername("root")));
    DatabaseService dbService = client.databaseServices().create(createDbService);

    // Create database
    CreateDatabase createDatabase =
        new CreateDatabase()
            .withName("test_filter_db")
            .withService(dbService.getFullyQualifiedName());
    Database database = client.databases().create(createDatabase);

    // Create database schema
    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName("test_filter_schema")
            .withDatabase(database.getFullyQualifiedName());
    DatabaseSchema dbSchema = client.databaseSchemas().create(createSchema);

    // Same exclusion semantics for the table entity: names containing "production" match the
    // table filter and are EXCLUDED; names without "production" do not match, so the workflow
    // triggers and rewrites the displayName.
    CreateTable createProdTable =
        new CreateTable()
            .withName("production_customer_data")
            .withDatabaseSchema(dbSchema.getFullyQualifiedName())
            .withDescription("Production table (matches filter -> excluded)")
            .withColumns(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.INT),
                    new Column().withName("data").withDataType(ColumnDataType.STRING)));
    Table prodTable = client.tables().create(createProdTable);
    LOG.debug("Created production table that matches filter (excluded): {}", prodTable.getName());

    CreateTable createDevTable =
        new CreateTable()
            .withName("dev_test_table")
            .withDatabaseSchema(dbSchema.getFullyQualifiedName())
            .withDescription("Dev table (does not match filter -> triggers)")
            .withColumns(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.INT),
                    new Column().withName("test_data").withDataType(ColumnDataType.STRING)));
    Table devTable = client.tables().create(createDevTable);
    LOG.debug("Created dev table that does not match filter (triggers): {}", devTable.getName());

    // Create workflow with entity-specific filters - using raw JSON like reference test
    String workflowJson =
        """
            {
              "name": "%s",
              "displayName": "Entity Specific Filter Workflow",
              "description": "Workflow to test entity-specific filtering for different entity types",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["glossaryTerm", "table"],
                  "events": ["Updated"],
                  "exclude": ["reviewers"],
                  "filter": %s
                },
                "output": ["relatedEntity", "updatedBy"]
              },
              "nodes": [
                {
                  "type": "startEvent",
                  "subType": "startEvent",
                  "name": "start",
                  "displayName": "Start"
                },
                {
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "name": "AddProcessedTag",
                  "displayName": "Add Processed Tag",
                  "config": {
                    "fieldName": "displayName",
                    "fieldValue": "[FILTERED] - Entity passed specific filter"
                  },
                  "input": ["relatedEntity", "updatedBy"],
                  "inputNamespaceMap": {
                    "relatedEntity": "global",
                    "updatedBy": "global"
                  },
                  "output": []
                },
                {
                  "type": "endEvent",
                  "subType": "endEvent",
                  "name": "end",
                  "displayName": "End"
                }
              ],
              "edges": [
                {
                  "from": "start",
                  "to": "AddProcessedTag"
                },
                {
                  "from": "AddProcessedTag",
                  "to": "end"
                }
              ],
              "config": {
                "storeStageStatus": false
              }
            }
            """
            .formatted(
                workflowName,
                JsonUtils.pojoToJson(
                    Map.of(
                        Entity.GLOSSARY_TERM,
                        excludedOrNotOwn(
                            Map.of("in", List.of("workflow", Map.of("var", "description"))),
                            glossary.getFullyQualifiedName() + "."),
                        Entity.TABLE,
                        excludedOrNotOwn(
                            Map.of("in", List.of("production", Map.of("var", "name"))),
                            dbService.getFullyQualifiedName() + "."))));

    CreateWorkflowDefinition workflow =
        MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class);

    // Create the workflow using direct HTTP call (bypasses SDK fluent API serialization bug)
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflow, RequestOptions.builder().build());
    assertNotNull(response);
    JsonNode created = MAPPER.readTree(response);
    assertTrue(created.has("id"));
    LOG.info("{} created successfully", workflowName);

    // Track the created workflow for cleanup
    trackWorkflowFromJson(created);

    waitForWorkflowDeployment(client, workflowName);
    assertWorkflowEventConsumerIsActive(client);

    // Store IDs for lambda expressions
    final UUID termToMatchId = termToMatch.getId();
    final UUID termNotToMatchId = termNotToMatch.getId();
    final UUID prodTableId = prodTable.getId();
    final UUID devTableId = devTable.getId();

    // Update entities to trigger the workflow
    LOG.info("Updating entities to trigger workflow events");

    // Update glossary terms to trigger events
    String termToMatchPatchStr =
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"This term has a description with the word workflow and is being updated.\"}]";
    JsonNode termToMatchPatch = MAPPER.readTree(termToMatchPatchStr);
    client.glossaryTerms().patch(termToMatchId, termToMatchPatch);

    String termNotToMatchPatchStr =
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"This term is being updated but should not match.\"}]";
    JsonNode termNotToMatchPatch = MAPPER.readTree(termNotToMatchPatchStr);
    client.glossaryTerms().patch(termNotToMatchId, termNotToMatchPatch);

    // Update tables to trigger events
    String prodTablePatchStr =
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"Updated production table\"}]";
    JsonNode prodTablePatch = MAPPER.readTree(prodTablePatchStr);
    client.tables().patch(prodTableId, prodTablePatch);

    String devTablePatchStr =
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"Updated dev table\"}]";
    JsonNode devTablePatch = MAPPER.readTree(devTablePatchStr);
    client.tables().patch(devTableId, devTablePatch);

    // Wait for the non-matching entities to be processed by the workflow. Matching entities are
    // silently excluded by the trigger filter, so we cannot wait on them: they never change.
    LOG.info("Waiting for workflow to process non-matching entities...");
    await()
        .atMost(Duration.ofSeconds(180))
        .pollDelay(Duration.ofMillis(500))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () -> {
              try {
                GlossaryTerm updatedTermNotToMatch = client.glossaryTerms().get(termNotToMatchId);
                Table updatedDevTable = client.tables().get(devTableId);

                boolean termProcessed =
                    updatedTermNotToMatch.getDisplayName() != null
                        && updatedTermNotToMatch.getDisplayName().startsWith("[FILTERED]");
                boolean tableProcessed =
                    updatedDevTable.getDisplayName() != null
                        && updatedDevTable.getDisplayName().startsWith("[FILTERED]");

                if (termProcessed && tableProcessed) {
                  LOG.debug("Both non-matching entities have been processed by workflow");
                  return true;
                }

                LOG.debug(
                    "Waiting... Term processed: {}, Table processed: {}",
                    termProcessed,
                    tableProcessed);
                return false;
              } catch (Exception e) {
                LOG.debug("Error checking entities: {}", e.getMessage());
                return false;
              }
            });

    // Verify results
    LOG.info("Verifying workflow results");

    // Entities that do NOT match filter should be processed (exclusion filter fell through).
    GlossaryTerm finalTermNotToMatch = client.glossaryTerms().get(termNotToMatchId);
    assertTrue(
        finalTermNotToMatch.getDisplayName().startsWith("[FILTERED]"),
        "GlossaryTerm without the excluded keyword should have been processed by workflow");
    LOG.info(
        "✓ GlossaryTerm without 'workflow' in description was processed (exclusion filter did not match)");

    Table finalDevTable = client.tables().get(devTableId);
    assertTrue(
        finalDevTable.getDisplayName().startsWith("[FILTERED]"),
        "Table without 'production' in name should have been processed by workflow");
    LOG.info("✓ Table without 'production' in name was processed (exclusion filter did not match)");

    // Entities that MATCH the filter must be excluded: the workflow must not touch them.
    GlossaryTerm finalTermToMatch = client.glossaryTerms().get(termToMatchId);
    assertFalse(
        finalTermToMatch.getDisplayName() != null
            && finalTermToMatch.getDisplayName().startsWith("[FILTERED]"),
        "GlossaryTerm matching the exclusion filter should NOT have been processed by workflow");
    LOG.info("✓ GlossaryTerm with 'workflow' in description was correctly excluded");

    Table finalProdTable = client.tables().get(prodTableId);
    assertFalse(
        finalProdTable.getDisplayName() != null
            && finalProdTable.getDisplayName().startsWith("[FILTERED]"),
        "Production table matching the exclusion filter should NOT have been processed");
    LOG.info("✓ Table with 'production' in name was correctly excluded");

    try {
      WorkflowDefinition wd = client.workflowDefinitions().getByName(workflowName, null);
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted {}", workflowName);
    } catch (Exception e) {
      LOG.warn("Error while deleting {}: {}", workflowName, e.getMessage());
    }

    LOG.info(
        "test_EntitySpecificFiltering completed successfully - Entity-specific filters working correctly!");
  }

  /**
   * An exclusion filter that also leaves out every entity whose fully qualified name does not hold
   * {@code ownName}, so the workflow only ever judges this test's entities.
   */
  private static String excludedOrNotOwn(Map<String, Object> excluded, String ownName) {
    return JsonUtils.pojoToJson(
        Map.of(
            "or",
            List.of(
                excluded,
                Map.of("!", Map.of("in", List.of(ownName, Map.of("var", "fullyQualifiedName")))))));
  }

  @Test
  void test_SuspendNonExistentWorkflow(TestInfo test) {
    LOG.info("Starting test_SuspendNonExistentWorkflow");
    OpenMetadataClient client = SdkClients.adminClient();

    String nonExistentWorkflowFqn = "NonExistentWorkflow_" + UUID.randomUUID();

    // Try to suspend a non-existent workflow
    ApiException exception =
        assertThrows(
            ApiException.class, () -> client.workflowDefinitions().suspend(nonExistentWorkflowFqn));

    assertEquals(404, exception.getStatusCode(), "Should return 404 for non-existent workflow");

    LOG.info("test_SuspendNonExistentWorkflow completed successfully");
  }

  @Test
  void test_UnauthorizedSuspendResume(TestInfo test) {
    LOG.info("Starting test_UnauthorizedSuspendResume");
    OpenMetadataClient adminClient = SdkClients.adminClient();

    // First create a workflow as admin
    String workflowJson =
        """
            {
              "name": "TestUnauthorizedWorkflow",
              "displayName": "Test Unauthorized Workflow",
              "description": "Workflow for testing unauthorized suspend/resume",
              "trigger": {
                "type": "noOp"
              },
              "nodes": [
                {
                  "type": "startEvent",
                  "subType": "startEvent",
                  "name": "start"
                },
                {
                  "type": "endEvent",
                  "subType": "endEvent",
                  "name": "end"
                }
              ],
              "edges": [
                {
                  "from": "start",
                  "to": "end"
                }
              ]
            }
            """;

    try {
      CreateWorkflowDefinition createWorkflowHead =
          MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class);

      WorkflowDefinition createdWorkflow =
          adminClient.workflowDefinitions().create(createWorkflowHead);
      String workflowFqn = createdWorkflow.getFullyQualifiedName();

      // Use the predefined Data Consumer client - has View permissions but not Edit/Suspend
      // The JWT token for dataConsumerClient includes "DataConsumer" role
      OpenMetadataClient testUserClient = user3().client();

      // Try to suspend without proper authorization
      ForbiddenException exception =
          assertThrows(
              ForbiddenException.class,
              () -> testUserClient.workflowDefinitions().suspend(workflowFqn));

      // Should get 403 Forbidden
      assertEquals(403, exception.getStatusCode(), "Should return 403 for unauthorized user");

    } catch (Exception e) {
      throw new RuntimeException(e);
    }

    LOG.info("test_UnauthorizedSuspendResume completed successfully");
  }

  /**
   * Regression guard for #31692. An approval task's assignees are a point-in-time snapshot owned by
   * the workflow: changing the tag's reviewers afterwards neither patches the open task nor starts
   * a new run. Row "owners": the workflow assigns owners and triggers on Created only, so the only
   * thing that could change the task was the removed repository sync, which overwrote the
   * assignees with the reviewer list inside the PATCH transaction. A task assigned to reviewers
   * follows a reviewer change instead: test_reviewerChangeMovesApprovalTaskToTheNewReviewer
   * (ADR:2026-12-09-derived-task-assignees-follow-the-entity).
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"owners"})
  void test_reviewerChangeDoesNotOverwriteOwnerAssignedApprovalTask(
      String assignedTo, TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);
    boolean ownersAssigned = "owners".equals(assignedTo);
    List<EntityReference> owners = ownersAssigned ? List.of(user1().ref()) : List.of();
    List<EntityReference> reviewers = List.of(user2().ref());
    UUID assignee = ownersAssigned ? user1().id() : user2().id();
    Set<UUID> neverAssignedBefore = ownersAssigned ? Set.of(user2().id()) : Set.of();
    List<EntityReference> newReviewers =
        ownersAssigned ? List.of(user2().ref(), user3().ref()) : List.of(user3().ref());
    Set<UUID> neverAssignedAfter =
        ownersAssigned ? Set.of(user2().id(), user3().id()) : Set.of(user3().id());

    // The workflow admits only this classification's tags.
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix("revguard"))
                    .withDescription("Classification for reviewer-change approval guard"));

    String workflowName = "reviewerChangeTagApproval_" + UUID.randomUUID();
    String workflowJson =
        """
            {
              "name": "%s",
              "displayName": "Tag Approval",
              "description": "Approval task on tag creation, assigned to %s",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["tag"],
                  "events": %s,
                  "exclude": %s,
                  "filter": %s
                },
                "output": ["relatedEntity", "updatedBy"]
              },
              "nodes": [
                {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
                {
                  "name": "ApproveTag",
                  "displayName": "Approve Tag",
                  "type": "userTask",
                  "subType": "userApprovalTask",
                  "config": {
                    "assignees": {"addReviewers": %s, "addOwners": %s, "candidates": []},
                    "approvalThreshold": 1,
                    "rejectionThreshold": 1,
                    "stageId": "review",
                    "stageDisplayName": "Review",
                    "taskStatus": "Open",
                    "assigneeStrategy": "reviewers-and-assignees",
                    "transitionMetadata": [
                      {"id": "approve", "label": "Approve", "targetStageId": "approved", "targetTaskStatus": "Approved", "resolutionType": "Approved", "formRef": "approve", "requiresComment": false},
                      {"id": "reject", "label": "Reject", "targetStageId": "rejected", "targetTaskStatus": "Rejected", "resolutionType": "Rejected", "formRef": "reject", "requiresComment": true}
                    ]
                  },
                  "inputNamespaceMap": {"relatedEntity": "global"}
                },
                {"name": "endApproved", "displayName": "End Approved", "type": "endEvent", "subType": "endEvent"},
                {"name": "endRejected", "displayName": "End Rejected", "type": "endEvent", "subType": "endEvent"}
              ],
              "edges": [
                {"from": "start", "to": "ApproveTag"},
                {"from": "ApproveTag", "to": "endApproved", "condition": "approve"},
                {"from": "ApproveTag", "to": "endRejected", "condition": "reject"}
              ],
              "config": {"storeStageStatus": true}
            }
            """
            .formatted(
                workflowName,
                assignedTo,
                ownersAssigned ? "[\"Created\"]" : "[\"Created\", \"Updated\"]",
                ownersAssigned ? "[]" : "[\"reviewers\"]",
                ownEntitiesFilterJson(Entity.TAG, classification.getFullyQualifiedName() + "."),
                !ownersAssigned,
                ownersAssigned);

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class),
                RequestOptions.builder().build());
    JsonNode created = MAPPER.readTree(createResponse);
    assertTrue(created.has("id"));
    trackWorkflowFromJson(created);
    waitForWorkflowDeployment(client, workflowName);
    assertWorkflowEventConsumerIsActive(client);

    Tag tag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("guardTag")
                    .withClassification(classification.getFullyQualifiedName())
                    .withDescription("Reviewer-change approval guard tag")
                    .withOwners(owners)
                    .withReviewers(reviewers));
    assertNotNull(tag.getEntityStatus(), "Tag should have an entity status");
    assertEquals(
        List.of(user2().id()), tag.getReviewers().stream().map(EntityReference::getId).toList());

    UUID workflowId = UUID.fromString(created.get("id").asText());
    Task task = awaitOpenApprovalTaskOfWorkflow(client, tag.getFullyQualifiedName(), workflowId);
    Set<UUID> assignees = assigneeIds(task);
    assertTrue(assignees.contains(assignee), "assignees=" + assignees);
    for (UUID never : neverAssignedBefore) {
      assertFalse(assignees.contains(never), "assignees=" + assignees);
    }

    Tag originalTag = client.tags().get(tag.getId());
    Tag withNewReviewers = JsonUtils.deepCopy(originalTag, Tag.class);
    withNewReviewers.setReviewers(newReviewers);
    Tag patched =
        client
            .tags()
            .patch(
                tag.getId(),
                JsonUtils.readTree(
                    JsonUtils.getJsonPatch(originalTag, withNewReviewers).toString()));
    assertEquals(
        newReviewers.stream().map(EntityReference::getId).collect(Collectors.toSet()),
        patched.getReviewers().stream().map(EntityReference::getId).collect(Collectors.toSet()));

    UUID taskId = task.getId();
    await("task " + taskId + " keeps its original assignees after the reviewer change")
        .during(Duration.ofSeconds(3))
        .atMost(Duration.ofSeconds(10))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              Task afterPatch = openApprovalTaskById(tag.getFullyQualifiedName(), taskId);
              assertNotNull(afterPatch, "The approval task must remain open");
              assertEquals(taskId, afterPatch.getId(), "The reviewer change must not supersede it");
              Set<UUID> afterAssignees = assigneeIds(afterPatch);
              assertTrue(afterAssignees.contains(assignee), "assignees=" + afterAssignees);
              for (UUID never : neverAssignedAfter) {
                assertFalse(afterAssignees.contains(never), "assignees=" + afterAssignees);
              }
            });
  }

  /**
   * #36148: Flowable gives a definition whose "key:version:id" exceeds 64 characters a bare
   * generated ID, so a key split from that ID named no workflow. The run got no WorkflowInstance,
   * its approval task was adopted by the default lifecycle, and approving it never finished the run.
   */
  @Test
  void test_longWorkflowNameKeepsItsApprovalTaskAndCompletesItsRun() throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);
    final Tag tag = createClassificationWithTags(client, "longEvent", 1).getFirst();
    final String workflowName = "ownerAssignedTagApproval_" + UUID.randomUUID();
    final UUID workflowId = deployLongNamedTagApprovalWorkflow(client, workflowName, tag);

    startTagWorkflowWithDescriptionChange(client, tag);
    final Task task =
        awaitOpenApprovalTaskOfWorkflow(client, tag.getFullyQualifiedName(), workflowId);
    final UUID runId = assertTaskBoundToRecordedRun(client, workflowName, task);
    approve(task);

    awaitRunFinishedWithTaskApproved(client, workflowName, runId, task);
  }

  /**
   * The approval stage of a run records the task it opened, so {@code stage.tasks} on
   * workflowInstanceStates tells a stage waiting on its task apart from one that opened none.
   */
  @Test
  void test_approvalStageRecordsTheTaskItOpened() throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);
    final Tag tag = createClassificationWithTags(client, "stageTask", 1).getFirst();
    final String workflowName = "stageRecordingTagApproval_" + UUID.randomUUID();
    final UUID workflowId =
        deployTagApprovalWorkflow(client, workflowName, tag, STAGE_RECORDING_EVENT_TAG_WORKFLOW);

    startTagWorkflowWithDescriptionChange(client, tag);
    final Task task =
        awaitOpenApprovalTaskOfWorkflow(client, tag.getFullyQualifiedName(), workflowId);

    await("approval stage to record the task it opened")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertEquals(
                    List.of(task.getId().toString()),
                    stageTaskIds(
                        client, workflowName, task.getWorkflowInstanceId(), "ApproveTag")));
  }

  private List<String> stageTaskIds(
      final OpenMetadataClient client,
      final String workflowName,
      final UUID runId,
      final String stageName)
      throws Exception {
    final String statesPath =
        "/v1/governance/workflowInstanceStates/%s/%s?startTs=0&endTs=%d&limit=100"
            .formatted(workflowName, runId, System.currentTimeMillis());
    final JsonNode stage =
        Stream.of(
                MAPPER.convertValue(
                    MAPPER
                        .readTree(executeWorkflowRequest(client, HttpMethod.GET, statesPath, null))
                        .path("data"),
                    JsonNode[].class))
            .map(state -> state.path("stage"))
            .filter(recorded -> stageName.equals(recorded.path("name").asText()))
            .findFirst()
            .orElseThrow();
    return Stream.of(MAPPER.convertValue(stage.path("tasks"), String[].class)).toList();
  }

  private UUID deployLongNamedTagApprovalWorkflow(
      final OpenMetadataClient client, final String workflowName, final Tag tag) throws Exception {
    return deployTagApprovalWorkflow(client, workflowName, tag, EVENT_TAG_WORKFLOW);
  }

  private UUID deployTagApprovalWorkflow(
      final OpenMetadataClient client,
      final String workflowName,
      final Tag tag,
      final String workflowTemplate)
      throws Exception {
    final JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(
                    workflowTemplate.formatted(
                        workflowName,
                        filterAdmittingOnly(tag),
                        TAG_APPROVAL_NODES_AND_EDGES.formatted("ApproveTag")),
                    CreateWorkflowDefinition.class)));
    trackWorkflowFromJson(created);
    waitForWorkflowDeployment(client, workflowName);
    assertWorkflowEventConsumerIsActive(client);
    assertFlowableGeneratedId(workflowName);
    assertFlowableGeneratedId(TriggerFactory.getTriggerWorkflowId(workflowName));
    return UUID.fromString(created.get("id").asText());
  }

  private static void startTagWorkflowWithDescriptionChange(
      final OpenMetadataClient client, final Tag tag) throws Exception {
    client
        .tags()
        .patch(
            tag.getId(),
            MAPPER.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"updated to start the long-named workflow\"}]"));
  }

  private UUID assertTaskBoundToRecordedRun(
      final OpenMetadataClient client, final String workflowName, final Task task) {
    final UUID runId = client.tasks().get(task.getId().toString()).getWorkflowInstanceId();
    assertNotNull(runId, "The approval task must carry the run it belongs to");
    assertDoesNotThrow(
        () -> workflowInstance(client, workflowName, runId.toString()),
        "The run must be recorded as a WorkflowInstance of " + workflowName);
    return runId;
  }

  private void awaitRunFinishedWithTaskApproved(
      final OpenMetadataClient client,
      final String workflowName,
      final UUID runId,
      final Task task) {
    await("long-named workflow run to finish once its approval task is approved")
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              assertEquals(
                  WorkflowInstance.WorkflowStatus.FINISHED.value(),
                  workflowInstanceStatus(client, workflowName, runId.toString()));
              assertEquals(
                  TaskEntityStatus.Approved,
                  client.tasks().get(task.getId().toString()).getStatus());
            });
  }

  /**
   * #36148 on the periodic trigger path: the per-entity-type trigger process {@code
   * <name>Trigger-tag} gets a bare generated ID, so the run its approval task points at was never
   * recorded as a WorkflowInstance, and the task carried no workflow UUID.
   */
  @Test
  void test_longPeriodicWorkflowNameRecordsItsRunAndBindsItsTask() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Tag tag = createClassificationWithTags(client, "longPeriodic", 1).getFirst();
    String workflowName = "longNamedPeriodicTagApproval_" + UUID.randomUUID();
    createPeriodicTagWorkflow(
        client,
        workflowName,
        tag.getClassification().getId(),
        TAG_APPROVAL_NODES_AND_EDGES.formatted("ApproveTag"));
    assertFlowableGeneratedId(
        PeriodicBatchEntityTrigger.getTriggerProcessKey(
            TriggerFactory.getTriggerWorkflowId(workflowName), Entity.TAG));

    client.workflowDefinitions().trigger(workflowName);
    UUID workflowId = client.workflowDefinitions().getByName(workflowName).getId();
    Task task = awaitOpenApprovalTaskOfWorkflow(client, tag.getFullyQualifiedName(), workflowId);

    assertEquals(
        onlyWorkflowInstance(client, workflowName).path("id").asText(),
        String.valueOf(client.tasks().get(task.getId().toString()).getWorkflowInstanceId()));
  }

  /**
   * An approval of every created tag the filter admits, asked of the tag's owners; takes the
   * workflow name and the trigger filter.
   */
  private static final String OWNER_APPROVAL_TAG_WORKFLOW =
      """
      {
        "name": "%s",
        "displayName": "Owner Assigned Tag Approval",
        "description": "Approval task assigned to owners, triggered on tag creation only",
        "trigger": {
          "type": "eventBasedEntity",
          "config": {
            "entityTypes": ["tag"],
            "events": ["Created"],
            "filter": %s
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
          {
            "name": "ApproveTag",
            "displayName": "Approve Tag",
            "type": "userTask",
            "subType": "userApprovalTask",
            "config": {
              "assignees": {"addReviewers": false, "addOwners": true, "candidates": []},
              "approvalThreshold": 1,
              "rejectionThreshold": 1,
              "stageId": "review",
              "stageDisplayName": "Review",
              "taskStatus": "Open",
              "assigneeStrategy": "reviewers-and-assignees",
              "transitionMetadata": [
                {"id": "approve", "label": "Approve", "targetStageId": "approved", "targetTaskStatus": "Approved", "resolutionType": "Approved", "formRef": "approve", "requiresComment": false},
                {"id": "reject", "label": "Reject", "targetStageId": "rejected", "targetTaskStatus": "Rejected", "resolutionType": "Rejected", "formRef": "reject", "requiresComment": true}
              ]
            },
            "inputNamespaceMap": {"relatedEntity": "global"}
          },
          {"name": "endApproved", "displayName": "End Approved", "type": "endEvent", "subType": "endEvent"},
          {"name": "endRejected", "displayName": "End Rejected", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [
          {"from": "start", "to": "ApproveTag"},
          {"from": "ApproveTag", "to": "endApproved", "condition": "approve"},
          {"from": "ApproveTag", "to": "endRejected", "condition": "reject"}
        ],
        "config": {"storeStageStatus": true}
      }
      """;

  /**
   * Closing a workflow-managed approval task through the API ends the run waiting on it: the run is
   * recorded as CANCELLED and no Flowable process is left for it, so the run neither waits forever
   * nor takes its approve or reject branch.
   */
  @Test
  void test_closingApprovalTaskCancelsItsWorkflowRun(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(
                        ns.prefix("closeTask")
                            .substring(0, Math.min(25, ns.prefix("closeTask").length())))
                    .withDescription("Classification for closing an approval task"));
    String workflowName = "closeTaskApproval" + UUID.randomUUID().toString().substring(0, 8);
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(
                    OWNER_APPROVAL_TAG_WORKFLOW.formatted(
                        workflowName,
                        ownEntitiesFilterJson(
                            Entity.TAG, classification.getFullyQualifiedName() + ".")),
                    CreateWorkflowDefinition.class)));
    trackWorkflowFromJson(created);
    waitForWorkflowDeployment(client, workflowName);
    assertWorkflowEventConsumerIsActive(client);
    Tag tag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("closedTaskTag")
                    .withClassification(classification.getFullyQualifiedName())
                    .withDescription("Tag whose approval task is closed")
                    .withOwners(List.of(user1().ref())));
    Task task = awaitOpenApprovalTaskAssignedTo(client, tag.getFullyQualifiedName(), user1().id());
    String workflowInstanceId = task.getWorkflowInstanceId().toString();
    // The open task is visible before Flowable commits the run's process rows.
    await("the process of " + workflowInstanceId + " to be running")
        .atMost(Duration.ofSeconds(10))
        .until(() -> !processInstanceIdsForBusinessKey(workflowInstanceId).isEmpty());
    // The run's business key alone narrows the lookup to this task, so finding it never falls back
    // to the unindexed match on the customTaskId variable.
    assertEquals(
        1,
        WorkflowHandler.getInstance()
            .getProcessEngineConfiguration()
            .getTaskService()
            .createTaskQuery()
            .processVariableValueEquals("customTaskId", task.getId().toString())
            .processInstanceBusinessKey(workflowInstanceId)
            .count());
    EntityStatus tagStatusBeforeClose = client.tags().get(tag.getId().toString()).getEntityStatus();

    Task closed =
        MAPPER.readValue(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                "/v1/tasks/%s/close?comment=no-longer-needed".formatted(task.getId()),
                null),
            Task.class);

    assertEquals(TaskEntityStatus.Cancelled, closed.getStatus());
    assertTrue(processInstanceIdsForBusinessKey(workflowInstanceId).isEmpty());
    JsonNode instance =
        StreamSupport.stream(workflowInstances(client, workflowName).spliterator(), false)
            .filter(run -> workflowInstanceId.equals(run.path("id").asText()))
            .findFirst()
            .orElseThrow();
    assertEquals(
        WorkflowInstance.WorkflowStatus.CANCELLED.value(),
        instance.path("status").asText(),
        instance.toString());
    assertEquals(tagStatusBeforeClose, client.tags().get(tag.getId().toString()).getEntityStatus());
  }

  /** A user approval asked of one candidate; takes the node name and the user's id, FQN and name. */
  private static final String CANDIDATE_APPROVAL_NODE =
      """
        {
          "name": "%1$s",
          "displayName": "%1$s",
          "type": "userTask",
          "subType": "userApprovalTask",
          "config": {
            "assignees": {
              "addReviewers": false,
              "addOwners": false,
              "candidates": [{"id": "%2$s", "type": "user", "fullyQualifiedName": "%3$s", "name": "%3$s"}]
            },
            "approvalThreshold": 1,
            "rejectionThreshold": 1
          },
          "inputNamespaceMap": {"relatedEntity": "global"}
        }""";

  private static String candidateApprovalNode(String name, User candidate) {
    return CANDIDATE_APPROVAL_NODE.formatted(
        name, candidate.getId(), candidate.getFullyQualifiedName());
  }

  /** One approval per entity of the batch, then the end. */
  private static String batchApprovalNodes(User candidate) {
    return """
        "nodes": [
          {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
          %s,
          {"name": "approved", "displayName": "Approved", "type": "endEvent", "subType": "endEvent"},
          {"name": "rejected", "displayName": "Rejected", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [
          {"from": "start", "to": "ApproveEntity"},
          {"from": "ApproveEntity", "to": "approved", "condition": "approve"},
          {"from": "ApproveEntity", "to": "rejected", "condition": "reject"}
        ]"""
        .formatted(candidateApprovalNode("ApproveEntity", candidate));
  }

  /**
   * A periodic batch's approval node waits on the run's one batch approval task. Closing that task
   * ends each batch waiting on it on its own, so no batch is left waiting on a closed task and the
   * trigger finishes the run normally; the run is not cancelled, and no root is torn down.
   */
  @Test
  void test_closingTheApprovalTaskOfAPeriodicBatchEndsItsProcessesAndLetsTheRunFinish(
      TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    List<Table> tables =
        IntStream.range(0, 2)
            .mapToObj(
                i ->
                    TableTestFactory.createWithName(
                        ns, schema.getFullyQualifiedName(), "batchApproval%d".formatted(i)))
            .toList();
    tables.forEach(
        table ->
            waitForEntityIndexedInSearch(
                client, "table_search_index", table.getFullyQualifiedName()));
    String workflowName = periodicWorkflowName("tCloseBatchTask");
    createPeriodicWorkflow(
        client,
        workflowName,
        new BatchScope(Entity.TABLE, "databaseSchema.id", schema.getId()),
        batchApprovalNodes(user1().user()));
    client.workflowDefinitions().trigger(workflowName);
    String taskId = awaitBatchApprovalTask(client, workflowName).path("id").asText();
    awaitAllItemsAdded(client, taskId, tables.size());
    Task approval = client.tasks().get(taskId);

    // A task on the same run and asset that no batch waits on ends nothing when it is closed.
    String runId = approval.getWorkflowInstanceId().toString();
    List<String> processes = processInstanceIdsForBusinessKey(runId);
    closeThroughApi(client, approvalWithoutRuntimeLink(approval, approval.getAbout()));
    assertEquals(processes, processInstanceIdsForBusinessKey(runId));
    closeThroughApi(client, approval);

    assertEquals(
        WorkflowInstance.WorkflowStatus.FINISHED.value(),
        awaitOnlyInstanceEnded(client, workflowName).path("status").asText());
    assertEquals(
        0,
        WorkflowHandler.getInstance().countWorkingBatches(runId, workflowName),
        "No batch is left waiting on the closed task");
  }

  /**
   * Two approvals waiting in parallel branches of one run belong to the same process. Closing one
   * ends that process, so the other approval cannot be decided any more and is closed with it.
   */
  @ParameterizedTest
  @CsvSource({"false, true", "false, false", "true, true", "true, false"})
  void test_closingOneOfParallelApprovalsClosesItsSibling(
      boolean statusChangeDuringReview, boolean closeTaskNamedByProcess, TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix("parallel"))
                    .withDescription("Classification for parallel approvals"));
    Classification otherClassification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix("control"))
                    .withDescription("Second classification for approvals of same-named tags"));
    String workflowName = "parallelApprovals" + UUID.randomUUID().toString().substring(0, 8);
    String workflowJson =
        """
        {
          "name": "%s",
          "displayName": "Parallel Approvals",
          "description": "Two approvals of every created tag the filter admits, asked in parallel",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {"entityTypes": ["tag"], "events": ["Created"], "filter": %s},
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
            {"name": "fork", "displayName": "Fork", "type": "gateway", "subType": "parallelGateway"},
            %s,
            %s,
            {"name": "endFirstApproved", "displayName": "First Approved", "type": "endEvent", "subType": "endEvent"},
            {"name": "endFirstRejected", "displayName": "First Rejected", "type": "endEvent", "subType": "endEvent"},
            {"name": "endSecondApproved", "displayName": "Second Approved", "type": "endEvent", "subType": "endEvent"},
            {"name": "endSecondRejected", "displayName": "Second Rejected", "type": "endEvent", "subType": "endEvent"}
          ],
          "edges": [
            {"from": "start", "to": "fork"},
            {"from": "fork", "to": "FirstApproval"},
            {"from": "fork", "to": "SecondApproval"},
            {"from": "FirstApproval", "to": "endFirstApproved", "condition": "approve"},
            {"from": "FirstApproval", "to": "endFirstRejected", "condition": "reject"},
            {"from": "SecondApproval", "to": "endSecondApproved", "condition": "approve"},
            {"from": "SecondApproval", "to": "endSecondRejected", "condition": "reject"}
          ],
          "config": {"storeStageStatus": false}
        }
        """
            .formatted(
                workflowName,
                // Both classifications carry the test's short prefix, so the filter admits only
                // their tags.
                ownEntitiesFilterJson(Entity.TAG, ns.shortPrefix() + "_"),
                candidateApprovalNode("FirstApproval", user1().user()),
                candidateApprovalNode("SecondApproval", user1().user()));
    trackWorkflowFromJson(
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class))));
    waitForWorkflowDeployment(client, workflowName);
    assertWorkflowEventConsumerIsActive(client);
    List<Task> controls =
        createTagWithParallelApprovals(client, otherClassification, "parallelApprovalTag");
    List<Task> approvals =
        createTagWithParallelApprovals(client, classification, "parallelApprovalTag");
    String workflowInstanceId = approvals.getFirst().getWorkflowInstanceId().toString();
    await("both approval branches committed")
        .atMost(Duration.ofSeconds(30))
        .until(() -> approvals.stream().anyMatch(task -> flowableTaskCount(task) == 2));

    // The run matches, but the same-named tag belongs to a different classification.
    List<String> processes = processInstanceIdsForBusinessKey(workflowInstanceId);
    closeThroughApi(
        client, approvalWithoutRuntimeLink(approvals.getFirst(), controls.getFirst().getAbout()));
    assertEquals(processes, processInstanceIdsForBusinessKey(workflowInstanceId));

    Task closing =
        approvals.stream()
            .filter(task -> (flowableTaskCount(task) > 0) == closeTaskNamedByProcess)
            .findFirst()
            .orElseThrow();
    Task sibling =
        approvals.stream()
            .filter(task -> !task.getId().equals(closing.getId()))
            .findFirst()
            .orElseThrow();
    if (statusChangeDuringReview) {
      TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
      CompletableFuture<Void> statusChange;
      try (TaskResolutionScope ignored = TaskResolutionScope.open(sibling.getId())) {
        statusChange =
            CompletableFuture.runAsync(
                () ->
                    tasks.executeInTransaction(
                        () -> {
                          tasks.closeApprovalTasksForEntity(
                              closing.getAbout(), "admin", "Tag left review");
                          return null;
                        }));
        await("the status change committed its cancellation")
            .atMost(Duration.ofSeconds(30))
            .until(
                () ->
                    client.tasks().get(closing.getId().toString()).getStatus()
                        == TaskEntityStatus.Cancelled);
        assertEquals(
            TaskEntityStatus.Open, client.tasks().get(sibling.getId().toString()).getStatus());
        assertFalse(processInstanceIdsForBusinessKey(workflowInstanceId).isEmpty());
        // The reviewer has completed the engine step and still has to record the decision.
        tasks.resolveTask(
            sibling,
            new TaskResolution()
                .withType(TaskResolutionType.Rejected)
                .withResolvedBy(user1().ref())
                .withResolvedAt(System.currentTimeMillis()),
            user1().name());
      }
      statusChange.get(1, TimeUnit.MINUTES);
    } else {
      closeThroughApi(client, closing);
    }
    Task decidedSibling = client.tasks().get(sibling.getId().toString(), "resolution");
    assertEquals(
        statusChangeDuringReview ? TaskEntityStatus.Rejected : TaskEntityStatus.Cancelled,
        decidedSibling.getStatus());
    if (statusChangeDuringReview) {
      assertEquals(user1().id(), decidedSibling.getResolution().getResolvedBy().getId());
    }
    assertEquals(
        TaskEntityStatus.Cancelled, client.tasks().get(closing.getId().toString()).getStatus());
    assertTrue(processInstanceIdsForBusinessKey(workflowInstanceId).isEmpty());
    ChangeRequestITSupport.awaitWorkflowInstanceOf(
        closing, WorkflowInstance.WorkflowStatus.CANCELLED);
    assertTrue(
        listOpenApprovalTasks(client, closing.getAbout().getFullyQualifiedName())
            .getData()
            .isEmpty());
    for (Task control : controls) {
      assertEquals(
          TaskEntityStatus.Open, client.tasks().get(control.getId().toString()).getStatus());
    }
    assertFalse(
        processInstanceIdsForBusinessKey(controls.getFirst().getWorkflowInstanceId().toString())
            .isEmpty());
  }

  private List<Task> createTagWithParallelApprovals(
      OpenMetadataClient client, Classification classification, String tagName) {
    Tag tag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(tagName)
                    .withClassification(classification.getFullyQualifiedName())
                    .withDescription("Tag approved in two parallel branches"));
    return await("two parallel approval tasks for " + tag.getFullyQualifiedName())
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () -> listOpenApprovalTasks(client, tag.getFullyQualifiedName()).getData(),
            tasks -> tasks.size() == 2);
  }

  private Task approvalWithoutRuntimeLink(Task source, EntityReference about) {
    TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    final long now = System.currentTimeMillis();
    Task unlinked =
        tasks.create(
            null,
            new Task()
                .withId(UUID.randomUUID())
                .withCategory(TaskCategory.Approval)
                .withType(source.getType())
                .withCreatedAt(now)
                .withCreatedBy(user1().ref())
                .withAbout(about)
                .withAssignees(source.getAssignees())
                .withWorkflowDefinitionId(source.getWorkflowDefinitionId())
                .withWorkflowInstanceId(source.getWorkflowInstanceId())
                .withUpdatedBy("admin")
                .withUpdatedAt(now));
    assertEquals(0, flowableTaskCount(unlinked));
    return unlinked;
  }

  private Task closeThroughApi(OpenMetadataClient client, Task task) throws IOException {
    return MAPPER.readValue(
        executeWorkflowRequest(
            client,
            HttpMethod.POST,
            "/v1/tasks/%s/close?comment=no-longer-needed".formatted(task.getId()),
            null),
        Task.class);
  }

  private long flowableTaskCount(Task task) {
    return WorkflowHandler.getInstance()
        .getProcessEngineConfiguration()
        .getTaskService()
        .createTaskQuery()
        .processVariableValueEquals("customTaskId", task.getId().toString())
        .count();
  }

  // A table no edit has changed has no change description. An update that leaves it that way (an
  // edit undone within the same session, or a follow) is not a create, and the trigger filter must
  // not wave it through. A follow on a table with an earlier edit starts no run either: its run
  // would
  // judge that edit again and replace its open approval.
  @Test
  void test_updateThatLeavesNoChangeDescriptionIsJudgedNotTreatedAsCreate(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table undone = untouchedTable(admin, ns, "undone");
    Table followed = untouchedTable(admin, ns, "followed");
    Table changed = untouchedTable(admin, ns, "changed");
    Table sentinel = untouchedTable(admin, ns, "sentinel");
    DeployedWorkflow workflow =
        deployTargetTagWorkflow(admin, List.of(undone, followed, changed, sentinel));

    admin.tables().patch(undone.getId(), MAPPER.readTree(REMOVE_FIRST_TAG));
    admin.tables().patch(undone.getId(), MAPPER.readTree(tagAddPatch("PII.Sensitive")));
    follow(admin, followed);
    // A real change still reaches approval, so the workflow is live while the others are judged.
    admin.tables().patch(changed.getId(), MAPPER.readTree(tagAddPatch(TARGET_TAG)));
    awaitWorkflowTask(workflow, changed);
    UUID openApproval = workflowTasks(workflow, changed).getFirst().getId();

    // Events reach workflows in order: once the sentinel's later edit has its approval, both
    // follows before it have been handled. A follow starts no run, so the followed table has none
    // and the changed table keeps the approval it had.
    follow(admin, changed);
    admin.tables().patch(sentinel.getId(), MAPPER.readTree(tagAddPatch(TARGET_TAG)));
    awaitWorkflowTask(workflow, sentinel);
    assertEquals(
        List.of(openApproval), workflowTasks(workflow, changed).stream().map(Task::getId).toList());
    assertEquals(List.of(), runStatuses(workflow, followed));

    // A run that opens an approval waits on it; one the filter stops finishes. Each edit starts
    // one.
    awaitRunsFinished(workflow, undone, 2);
    assertTrue(workflowTasks(workflow, undone).isEmpty());
  }

  private void follow(OpenMetadataClient admin, Table table) throws Exception {
    admin
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/tables/%s/followers".formatted(table.getId()),
            admin.users().getByName("admin").getId(),
            RequestOptions.builder().build());
  }

  private record DeployedWorkflow(UUID id, String name) {}

  // Only this test's workflow: another workflow may open approvals on the same table.
  private List<Task> workflowTasks(DeployedWorkflow workflow, Table table) {
    return openApprovalTasks(table.getFullyQualifiedName()).stream()
        .filter(task -> workflow.id().equals(task.getWorkflowDefinitionId()))
        .toList();
  }

  private void awaitWorkflowTask(DeployedWorkflow workflow, Table table) {
    await("an approval from " + workflow.name() + " on " + table.getName())
        .atMost(Duration.ofMinutes(3))
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> !workflowTasks(workflow, table).isEmpty());
  }

  private void awaitRunsFinished(DeployedWorkflow workflow, Table table, int runs) {
    await("%d finished runs of %s on %s".formatted(runs, workflow.name(), table.getName()))
        .atMost(Duration.ofMinutes(3))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertEquals(Collections.nCopies(runs, "FINISHED"), runStatuses(workflow, table)));
  }

  private List<String> runStatuses(DeployedWorkflow workflow, Table table) throws IOException {
    String relatedEntity = "<#E::table::%s>".formatted(table.getFullyQualifiedName());
    List<String> statuses = new ArrayList<>();
    for (JsonNode instance : workflowInstances(SdkClients.adminClient(), workflow.name())) {
      if (relatedEntity.equals(instance.path("variables").path("global_relatedEntity").asText())) {
        statuses.add(instance.path("status").asText());
      }
    }
    return statuses;
  }

  private static final String TARGET_TAG = "PersonalData.SpecialCategory";
  private static final String REMOVE_FIRST_TAG = "[{\"op\":\"remove\",\"path\":\"/tags/0\"}]";

  private static String tagAddPatch(String tagFqn) {
    return """
        [{"op":"add","path":"/tags/0","value":{"tagFQN":"%s","source":"Classification",
          "labelType":"Manual","state":"Confirmed"}}]
        """
        .formatted(tagFqn);
  }

  // A table created with one tag and never edited since, so it carries no change description.
  private Table untouchedTable(OpenMetadataClient admin, TestNamespace ns, String name)
      throws Exception {
    DatabaseService service =
        admin.databaseServices().create(createDatabaseServiceRequest(ns.prefix(name + "_svc")));
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName(name + "_db")
                    .withService(service.getFullyQualifiedName()));
    DatabaseSchema schema =
        admin
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(name + "_schema")
                    .withDatabase(database.getFullyQualifiedName()));
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName(name + "_table")
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withOwners(List.of(user2().ref()))
                .withTags(
                    List.of(
                        new TagLabel()
                            .withTagFQN("PII.Sensitive")
                            .withSource(TagLabel.TagSource.CLASSIFICATION)
                            .withLabelType(TagLabel.LabelType.MANUAL)
                            .withState(TagLabel.State.CONFIRMED)))
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));
  }

  // Updated tables whose tag change touches TARGET_TAG go to their owners for approval; the filter
  // leaves every other table out.
  private DeployedWorkflow deployTargetTagWorkflow(OpenMetadataClient admin, List<Table> tables)
      throws Exception {
    String workflowName = "targetTag" + UUID.randomUUID().toString().substring(0, 8);
    String onlyTheseTables =
        tables.stream()
            .map(
                t ->
                    "{\"!=\":[{\"var\":\"fullyQualifiedName\"},\"%s\"]}"
                        .formatted(t.getFullyQualifiedName()))
            .collect(Collectors.joining(",", "{\"and\":[", "]}"));
    String workflowJson =
        """
        {
          "name": "%s",
          "displayName": "Target Tag Approval",
          "description": "Requests approval when a table's tag change involves the target tag",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "entityTypes": ["table"],
              "events": ["Updated"],
              "include": ["tags"],
              "exclude": [],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "Start"},
            {"type": "automatedTask", "subType": "checkChangeDescriptionTask", "name": "CheckTag",
             "config": {"condition": "OR", "rules": {"tags": ["%s"]}},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"type": "userTask", "subType": "userApprovalTask", "name": "Approve",
             "config": {"assignees": {"addReviewers": false, "addOwners": true, "candidates": []},
                        "approvalThreshold": 1, "rejectionThreshold": 1},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"type": "endEvent", "subType": "endEvent", "name": "NoTargetTagEnd"},
            {"type": "endEvent", "subType": "endEvent", "name": "ApprovedEnd"},
            {"type": "endEvent", "subType": "endEvent", "name": "RejectedEnd"}
          ],
          "edges": [
            {"from": "Start", "to": "CheckTag"},
            {"from": "CheckTag", "to": "NoTargetTagEnd", "condition": "false"},
            {"from": "CheckTag", "to": "Approve", "condition": "true"},
            {"from": "Approve", "to": "ApprovedEnd", "condition": "approve"},
            {"from": "Approve", "to": "RejectedEnd", "condition": "reject"}
          ]
        }
        """
            .formatted(
                workflowName, JsonUtils.pojoToJson(Map.of("table", onlyTheseTables)), TARGET_TAG);
    return new DeployedWorkflow(
        UUID.fromString(
            createWorkflow(admin, workflowName, (ObjectNode) MAPPER.readTree(workflowJson))),
        workflowName);
  }

  @Test
  void test_patchingTheWorkflowGraphNeedsEditAll(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient nonAdmin = user3().client();
    String workflowId =
        deployEntityGate(admin, "table", ns.prefix("graphPatchTable"), List.of("description"));
    String workflowPath = "%s/%s".formatted(BASE_PATH, workflowId);

    for (String path :
        List.of(
            "/trigger/config/filter/description",
            "/nodes/1/description",
            "/edges/1/condition",
            "/config/storeStageStatus")) {
      JsonNode patch =
          MAPPER.readTree(
              """
              [{"op": "add", "path": "%s", "value": "edited by a non-admin user"}]
              """
                  .formatted(path));
      OpenMetadataException forbidden =
          assertThrows(
              OpenMetadataException.class,
              () -> executeWorkflowRequest(nonAdmin, HttpMethod.PATCH, workflowPath, patch));
      assertEquals(403, forbidden.getStatusCode(), path);
    }

    String described =
        executeWorkflowRequest(
            nonAdmin,
            HttpMethod.PATCH,
            workflowPath,
            MAPPER.readTree(
                """
                [{"op": "replace", "path": "/description", "value": "edited by a non-admin user"}]
                """));
    assertEquals(
        "edited by a non-admin user", MAPPER.readTree(described).get("description").asText());
  }

  @Test
  void test_triggerFilterEntriesMustBeStrings(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String workflowId =
        deployEntityGate(admin, "table", ns.prefix("filterEntryTable"), List.of("description"));
    String workflowPath = "%s/%s".formatted(BASE_PATH, workflowId);

    for (String value : List.of("{\"nested\": \"value\"}", "[\"value\"]")) {
      JsonNode patch =
          MAPPER.readTree(
              """
              [{"op": "add", "path": "/trigger/config/filter/dashboard", "value": %s}]
              """
                  .formatted(value));
      OpenMetadataException rejected =
          assertThrows(
              OpenMetadataException.class,
              () -> executeWorkflowRequest(admin, HttpMethod.PATCH, workflowPath, patch));
      assertEquals(400, rejected.getStatusCode(), value);
    }

    JsonNode stored =
        MAPPER.readTree(executeWorkflowRequest(admin, HttpMethod.GET, workflowPath, null));
    assertTrue(stored.at("/trigger/config/filter/dashboard").isMissingNode());
  }

  // A task adopted by the default lifecycle carries that lifecycle's definition UUID, so selecting
  // by the workflow under test proves the task is still bound to it (#36148).
  private Task awaitOpenApprovalTaskOfWorkflow(
      OpenMetadataClient client, String entityFqn, UUID workflowDefinitionId) {
    return await("open approval task of workflow " + workflowDefinitionId + " on " + entityFqn)
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () ->
                openApprovalTasksOfWorkflow(client, entityFqn, workflowDefinitionId)
                    .findFirst()
                    .orElse(null),
            Objects::nonNull);
  }

  private Task openApprovalTaskOfWorkflow(
      OpenMetadataClient client, String entityFqn, UUID assigneeId, UUID workflowDefinitionId)
      throws Exception {
    return openApprovalTasksOfWorkflow(client, entityFqn, workflowDefinitionId)
        .filter(task -> assigneeIds(task).contains(assigneeId))
        .findFirst()
        .orElse(null);
  }

  private Stream<Task> openApprovalTasksOfWorkflow(
      OpenMetadataClient client, String entityFqn, UUID workflowDefinitionId) throws Exception {
    return listOpenApprovalTasks(client, entityFqn).getData().stream()
        .filter(task -> workflowDefinitionId.equals(task.getWorkflowDefinitionId()));
  }

  private Task awaitOpenApprovalTask(OpenMetadataClient client, String entityFqn) throws Exception {
    await("open approval task for " + entityFqn)
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertFalse(
                    listOpenApprovalTasks(client, entityFqn).getData().isEmpty(),
                    "Expected an open approval task for " + entityFqn));
    return listOpenApprovalTasks(client, entityFqn).getData().getFirst();
  }

  private void awaitOpenApprovalTaskCount(
      OpenMetadataClient client, String entityFqn, int expected) {
    await(expected + " open approval task(s) for " + entityFqn)
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertEquals(
                    expected,
                    listOpenApprovalTasks(client, entityFqn).getData().size(),
                    "Expected " + expected + " open approval task(s) for " + entityFqn));
  }

  private Task awaitApprovalTaskWithAssignees(
      OpenMetadataClient client, String entityFqn, List<String> expectedAssignees)
      throws Exception {
    await("approval task for " + entityFqn + " assigned to " + expectedAssignees)
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertNotNull(
                    approvalTaskWithAssignees(client, entityFqn, expectedAssignees),
                    "Expected an approval task assigned to " + expectedAssignees));
    return approvalTaskWithAssignees(client, entityFqn, expectedAssignees);
  }

  private Task approvalTaskWithAssignees(
      OpenMetadataClient client, String entityFqn, List<String> expectedAssignees)
      throws Exception {
    return listOpenApprovalTasks(client, entityFqn).getData().stream()
        .filter(
            task ->
                task.getAssignees() != null
                    && task.getAssignees().stream()
                        .map(EntityReference::getName)
                        .sorted()
                        .toList()
                        .equals(expectedAssignees))
        .findFirst()
        .orElse(null);
  }

  // An update event starts a new run whose approval task supersedes (cancels) the prior run's
  // open task for the same entity; the returned task is the one reviewers must act on.
  private Task awaitSupersedingApprovalTask(
      OpenMetadataClient client, String entityFqn, List<String> expectedAssignees, Task priorTask)
      throws Exception {
    await("approval task superseding " + priorTask.getId())
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              assertEquals(
                  TaskEntityStatus.Cancelled,
                  client.tasks().get(priorTask.getId().toString()).getStatus(),
                  "Prior run's task should be superseded by the update");
              Task current = approvalTaskWithAssignees(client, entityFqn, expectedAssignees);
              assertNotNull(current, "Expected a new approval task for " + expectedAssignees);
              assertNotEquals(priorTask.getId(), current.getId());
            });
    return approvalTaskWithAssignees(client, entityFqn, expectedAssignees);
  }

  private void awaitApprovedApprovalTask(OpenMetadataClient client, String entityFqn) {
    await("approved approval task for " + entityFqn)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              Map<String, String> approvedFilters = new HashMap<>();
              approvedFilters.put("status", TaskEntityStatus.Approved.value());
              approvedFilters.put("category", TaskCategory.Approval.value());
              approvedFilters.put("aboutEntity", entityFqn);
              assertFalse(
                  client.tasks().listWithFilters(approvedFilters).getData().isEmpty(),
                  "Should have at least one approved task");
            });
  }

  private void awaitWorkflowSuspended(
      OpenMetadataClient client, String workflowId, boolean expectedSuspended) {
    await("workflow " + workflowId + " suspended=" + expectedSuspended)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertEquals(
                    expectedSuspended,
                    Boolean.TRUE.equals(
                        client.workflowDefinitions().get(workflowId).getSuspended())));
  }

  private Task awaitOpenApprovalTaskForEntity(String entityFqn) {
    await("open approval task for " + entityFqn)
        .atMost(Duration.ofMinutes(5))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> !openApprovalTasks(entityFqn).isEmpty());
    List<Task> tasks = openApprovalTasks(entityFqn);
    assertFalse(tasks.isEmpty(), "Expected an open approval task for " + entityFqn);
    return tasks.get(0);
  }

  private Task openApprovalTaskById(String entityFqn, UUID taskId) {
    return openApprovalTasks(entityFqn).stream()
        .filter(t -> taskId.equals(t.getId()))
        .findFirst()
        .orElse(null);
  }

  private List<Task> openApprovalTasks(String entityFqn) {
    List<Task> tasks;
    try {
      ListResponse<Task> response =
          SdkClients.adminClient()
              .tasks()
              .listWithFilters(
                  Map.of(
                      "limit",
                      "100",
                      "status",
                      TaskEntityStatus.Open.value(),
                      "aboutEntity",
                      entityFqn));
      tasks = response.getData() == null ? List.of() : response.getData();
    } catch (RuntimeException e) {
      tasks = List.of();
    }
    return tasks;
  }

  //  @Order(35)
  //  @Test
  void test_MutualExclusivitySmartReplacement(TestNamespace ns) throws JsonProcessingException {
    OpenMetadataClient client = SdkClients.adminClient();
    LOG.info("Starting test_MutualExclusivitySmartReplacement");

    // Ensure we have database schema for table creation
    // Create database service
    CreateDatabaseService createService =
        new CreateDatabaseService()
            .withName(ns.prefix("mutex_db_service"))
            .withServiceType(DatabaseServiceType.Mysql)
            .withConnection(new DatabaseConnection().withConfig(new HashMap<>()));

    DatabaseService mutexDbService = client.databaseServices().create(createService);

    CreateDatabase createDb =
        new CreateDatabase()
            .withName(ns.prefix("mutex_db"))
            .withService(mutexDbService.getFullyQualifiedName());
    Database mutexDb = client.databases().create(createDb);

    CreateDatabaseSchema createSch =
        new CreateDatabaseSchema()
            .withName(ns.prefix("mutex_sc"))
            .withDatabase(mutexDb.getFullyQualifiedName());
    DatabaseSchema mutexSchema = client.databaseSchemas().create(createSch);

    // Step 1: Create classification with mutual exclusivity
    CreateClassification createClassification =
        new CreateClassification()
            .withName(ns.prefix("MutualExclusiveClassification"))
            .withDescription("Classification with mutually exclusive tags")
            .withMutuallyExclusive(true)
            .withProvider(ProviderType.USER);
    Classification classification = client.classifications().create(createClassification);
    LOG.debug("Created mutually exclusive classification: {}", classification.getName());

    // Create glossary with mutual exclusivity
    CreateGlossary createGlossary =
        new CreateGlossary()
            .withName(ns.prefix("MutualExclusiveGlossary"))
            .withDisplayName("Mutual Exclusive Glossary")
            .withDescription("Glossary with mutually exclusive terms")
            .withMutuallyExclusive(true);
    Glossary glossary = client.glossaries().create(createGlossary);
    LOG.debug("Created mutually exclusive glossary: {}", glossary.getName());

    // Step 2: Create 2 tags under the classification
    CreateTag createTag1 =
        new CreateTag()
            .withName("Tag1")
            .withDescription("First tag in mutually exclusive classification")
            .withClassification(classification.getName());
    Tag tag1 = client.tags().create(createTag1);
    LOG.debug("Created tag1: {}", tag1.getFullyQualifiedName());

    CreateTag createTag2 =
        new CreateTag()
            .withName("Tag2")
            .withDescription("Second tag in mutually exclusive classification")
            .withClassification(classification.getName());
    Tag tag2 = client.tags().create(createTag2);
    LOG.debug("Created tag2: {}", tag2.getFullyQualifiedName());

    // Create 2 glossary terms under the glossary
    CreateGlossaryTerm createTerm1 =
        new CreateGlossaryTerm()
            .withName("Term1")
            .withDisplayName("Term 1")
            .withDescription("First term in mutually exclusive glossary")
            .withGlossary(glossary.getFullyQualifiedName());
    GlossaryTerm term1 = client.glossaryTerms().create(createTerm1);
    LOG.debug("Created term1: {}", term1.getFullyQualifiedName());

    CreateGlossaryTerm createTerm2 =
        new CreateGlossaryTerm()
            .withName("Term2")
            .withDisplayName("Term 2")
            .withDescription("Second term in mutually exclusive glossary")
            .withGlossary(glossary.getFullyQualifiedName());
    GlossaryTerm term2 = client.glossaryTerms().create(createTerm2);
    LOG.debug("Created term2: {}", term2.getFullyQualifiedName());

    // Step 3: Create a table and add tag1 and term1
    CreateTable createTable =
        new CreateTable()
            .withName(ns.prefix("test_mutex_table"))
            .withDatabaseSchema(mutexSchema.getFullyQualifiedName())
            .withDescription("Test table for mutual exclusivity smart replacement")
            .withColumns(
                List.of(
                    new Column().withName("col1").withDataType(ColumnDataType.STRING),
                    new Column().withName("col2").withDataType(ColumnDataType.INT)));
    Table table = client.tables().create(createTable);
    LOG.debug("Created test table: {}", table.getName());

    // Add tag1 and term1 to the table using Patch
    Table originalTable = table;
    List<TagLabel> initialTags = new ArrayList<>();

    // Add tag1
    TagLabel tagLabel1 = new TagLabel();
    tagLabel1.setTagFQN(tag1.getFullyQualifiedName());
    tagLabel1.setLabelType(TagLabel.LabelType.MANUAL);
    tagLabel1.setState(TagLabel.State.CONFIRMED);
    tagLabel1.setSource(TagLabel.TagSource.CLASSIFICATION);
    initialTags.add(tagLabel1);

    // Add term1
    TagLabel termLabel1 = new TagLabel();
    termLabel1.setTagFQN(term1.getFullyQualifiedName());
    termLabel1.setLabelType(TagLabel.LabelType.MANUAL);
    termLabel1.setState(TagLabel.State.CONFIRMED);
    termLabel1.setSource(TagLabel.TagSource.GLOSSARY);
    termLabel1.setName(term1.getName());
    termLabel1.setDisplayName(term1.getDisplayName());
    initialTags.add(termLabel1);

    Table updatedTableObj = JsonUtils.deepCopy(originalTable, Table.class);
    updatedTableObj.setTags(initialTags);

    table =
        client
            .tables()
            .patch(
                originalTable.getId(),
                JsonUtils.readTree(
                    JsonUtils.getJsonPatch(originalTable, updatedTableObj).toString()));
    LOG.debug(
        "Added initial tag1 ({}) and term1 ({}) to table",
        tag1.getFullyQualifiedName(),
        term1.getFullyQualifiedName());

    // Step 4: Create workflow that tries to add tag2 and term2 (mutually exclusive with tag1 and
    // term1)
    //    String workflowJson =
    //        String.format(
    //            """
    //            {
    //              "name": "%s",
    //              "displayName": "Mutual Exclusivity Workflow",
    //              "description": "Test workflow for mutual exclusivity smart replacement",
    //              "trigger": {
    //                "type": "periodicBatchEntity",
    //                "config": {
    //                  "entityTypes": ["table"],
    //                  "schedule": {
    //                    "scheduleTimeline": "None"
    //                  },
    //                  "batchSize": 100,
    //                  "filters": {}
    //                },
    //                "output": [
    //                  "relatedEntity",
    //                  "updatedBy"
    //                ]
    //              },
    //              "nodes": [
    //                {
    //                  "type": "startEvent",
    //                  "subType": "startEvent",
    //                  "name": "StartNode",
    //                  "displayName": "Start"
    //                },
    //                {
    //                  "type": "automatedTask",
    //                  "subType": "setEntityAttributeTask",
    //                  "name": "SetEntityAttribute_2",
    //                  "displayName": "Set Tags",
    //                  "config": {
    //                    "fieldName": "tags",
    //                    "fieldValue": "%s"
    //                  },
    //                  "input": [
    //                    "relatedEntity",
    //                    "updatedBy"
    //                  ],
    //                  "inputNamespaceMap": {
    //                    "relatedEntity": "global",
    //                    "updatedBy": "global"
    //                  },
    //                  "output": []
    //                },
    //                {
    //                  "type": "automatedTask",
    //                  "subType": "setEntityAttributeTask",
    //                  "name": "SetEntityAttribute_3",
    //                  "displayName": "Set Glossary Term",
    //                  "config": {
    //                    "fieldName": "glossaryTerms",
    //                    "fieldValue": "%s"
    //                  },
    //                  "input": [
    //                    "relatedEntity",
    //                    "updatedBy"
    //                  ],
    //                  "inputNamespaceMap": {
    //                    "relatedEntity": "global",
    //                    "updatedBy": "global"
    //                  },
    //                  "output": []
    //                },
    //                {
    //                  "type": "endEvent",
    //                  "subType": "endEvent",
    //                  "name": "EndNode_4",
    //                  "displayName": "End"
    //                }
    //              ],
    //              "edges": [
    //                {
    //                  "from": "SetEntityAttribute_3",
    //                  "to": "EndNode_4"
    //                },
    //                {
    //                  "from": "SetEntityAttribute_2",
    //                  "to": "SetEntityAttribute_3"
    //                },
    //                {
    //                  "from": "StartNode",
    //                  "to": "SetEntityAttribute_2"
    //                }
    //              ],
    //              "config": {
    //                "storeStageStatus": true
    //              }
    //            }
    //            """,
    //            ns.prefix("MutualExclusivityWorkflow"),
    //            tag2.getFullyQualifiedName(),
    //            term2.getFullyQualifiedName());

    ObjectMapper om = new ObjectMapper();

    // ---- trigger ----
    Map<String, Object> schedule = new LinkedHashMap<>();
    schedule.put("scheduleTimeline", "None");

    Map<String, Object> triggerConfig = new LinkedHashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("schedule", schedule);
    triggerConfig.put("batchSize", 100);
    triggerConfig.put("filters", new LinkedHashMap<>());

    Map<String, Object> trigger = new LinkedHashMap<>();
    trigger.put("type", "periodicBatchEntity");
    trigger.put("config", triggerConfig);
    trigger.put("output", List.of("relatedEntity", "updatedBy"));

    // ---- nodes ----
    Map<String, Object> startNode = new LinkedHashMap<>();
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");
    startNode.put("name", "StartNode");
    startNode.put("displayName", "Start");

    Map<String, Object> setTagsConfig = new LinkedHashMap<>();
    setTagsConfig.put("fieldName", "tags");
    setTagsConfig.put("fieldValue", tag2.getFullyQualifiedName());

    Map<String, Object> setTagsNode = new LinkedHashMap<>();
    setTagsNode.put("type", "automatedTask");
    setTagsNode.put("subType", "setEntityAttributeTask");
    setTagsNode.put("name", "SetEntityAttribute_2");
    setTagsNode.put("displayName", "Set Tags");
    setTagsNode.put("config", setTagsConfig);
    setTagsNode.put("input", List.of("relatedEntity", "updatedBy"));

    Map<String, Object> setTagsNamespaceMap = new LinkedHashMap<>();
    setTagsNamespaceMap.put("relatedEntity", "global");
    setTagsNamespaceMap.put("updatedBy", "global");
    setTagsNode.put("inputNamespaceMap", setTagsNamespaceMap);
    setTagsNode.put("output", List.of());

    Map<String, Object> setGlossaryConfig = new LinkedHashMap<>();
    setGlossaryConfig.put("fieldName", "glossaryTerms");
    setGlossaryConfig.put("fieldValue", term2.getFullyQualifiedName());

    Map<String, Object> setGlossaryNode = new LinkedHashMap<>();
    setGlossaryNode.put("type", "automatedTask");
    setGlossaryNode.put("subType", "setEntityAttributeTask");
    setGlossaryNode.put("name", "SetEntityAttribute_3");
    setGlossaryNode.put("displayName", "Set Glossary Term");
    setGlossaryNode.put("config", setGlossaryConfig);
    setGlossaryNode.put("input", List.of("relatedEntity", "updatedBy"));

    Map<String, Object> setGlossaryNamespaceMap = new LinkedHashMap<>();
    setGlossaryNamespaceMap.put("relatedEntity", "global");
    setGlossaryNamespaceMap.put("updatedBy", "global");
    setGlossaryNode.put("inputNamespaceMap", setGlossaryNamespaceMap);
    setGlossaryNode.put("output", List.of());

    Map<String, Object> endNode = new LinkedHashMap<>();
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");
    endNode.put("name", "EndNode_4");
    endNode.put("displayName", "End");

    List<Object> nodes = List.of(startNode, setTagsNode, setGlossaryNode, endNode);

    // ---- edges ----
    Map<String, Object> e1 = new LinkedHashMap<>();
    e1.put("from", "SetEntityAttribute_3");
    e1.put("to", "EndNode_4");

    Map<String, Object> e2 = new LinkedHashMap<>();
    e2.put("from", "SetEntityAttribute_2");
    e2.put("to", "SetEntityAttribute_3");

    Map<String, Object> e3 = new LinkedHashMap<>();
    e3.put("from", "StartNode");
    e3.put("to", "SetEntityAttribute_2");

    List<Object> edges = List.of(e1, e2, e3);

    // ---- top-level config ----
    Map<String, Object> topConfig = new LinkedHashMap<>();
    topConfig.put("storeStageStatus", true);

    // ---- root workflow ----
    Map<String, Object> workflowJson = new LinkedHashMap<>();
    workflowJson.put("name", ns.prefix("MutualExclusivityWorkflow"));
    workflowJson.put("displayName", "Mutual Exclusivity Workflow");
    workflowJson.put("description", "Test workflow for mutual exclusivity smart replacement");
    workflowJson.put("trigger", trigger);
    workflowJson.put("nodes", nodes);
    workflowJson.put("edges", edges);
    workflowJson.put("config", topConfig);

    String workflowString = om.writeValueAsString(workflowJson);

    CreateWorkflowDefinition workflow =
        JsonUtils.readValue(workflowString, CreateWorkflowDefinition.class);

    // Create the workflow using direct HTTP call (bypasses SDK fluent API serialization bug)
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflow, RequestOptions.builder().build());
    assertNotNull(response);
    JsonNode created = MAPPER.readTree(response);
    assertTrue(created.has("id"));
    LOG.debug("MutualExclusivityWorkflow created successfully");

    // Track the created workflow for cleanup
    trackWorkflowFromJson(created);

    // Step 5: Trigger the workflow
    String workflowName = ns.prefix("MutualExclusivityWorkflow");
    String triggerPath = BASE_PATH + "/name/" + workflowName + "/trigger";
    executeWithDeadlockRetry(
        () -> {
          try {
            return client
                .getHttpClient()
                .executeForString(
                    HttpMethod.POST, triggerPath, "{}", RequestOptions.builder().build());
          } catch (Exception e) {
            throw new RuntimeException("Failed to trigger workflow", e);
          }
        },
        "trigger-" + workflowName);
    LOG.debug("Workflow triggered successfully");

    final UUID tableId = table.getId();

    // Step 6: Wait for workflow to process and assert tags are replaced
    await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .pollDelay(Duration.ofMillis(500))
        .until(
            () -> {
              try {
                Table checkTable = client.tables().get(tableId.toString(), "tags");
                LOG.debug("Checking table tags: {}", checkTable.getTags());
                if (checkTable.getTags() != null) {
                  // Check that tag1 is REPLACED by tag2 (mutually exclusive)
                  boolean hasTag1 =
                      checkTable.getTags().stream()
                          .anyMatch(tag -> tag1.getFullyQualifiedName().equals(tag.getTagFQN()));
                  boolean hasTag2 =
                      checkTable.getTags().stream()
                          .anyMatch(tag -> tag2.getFullyQualifiedName().equals(tag.getTagFQN()));
                  // Check that term1 is REPLACED by term2 (mutually exclusive)
                  boolean hasTerm1 =
                      checkTable.getTags().stream()
                          .anyMatch(tag -> term1.getFullyQualifiedName().equals(tag.getTagFQN()));
                  boolean hasTerm2 =
                      checkTable.getTags().stream()
                          .anyMatch(tag -> term2.getFullyQualifiedName().equals(tag.getTagFQN()));

                  // Both tag1 and term1 should be replaced
                  return !hasTag1 && hasTag2 && !hasTerm1 && hasTerm2;
                }
                return false;
              } catch (Exception e) {
                LOG.warn("Error checking table tags: {}", e.getMessage());
                return false;
              }
            });

    // Verify smart replacement occurred
    Table updatedTable = client.tables().get(table.getId().toString(), "tags");
    assertNotNull(updatedTable);
    assertNotNull(updatedTable.getTags());

    // Tag1 should be REPLACED by Tag2 (mutually exclusive in same classification)
    boolean hasTag1 =
        updatedTable.getTags().stream()
            .anyMatch(tag -> tag1.getFullyQualifiedName().equals(tag.getTagFQN()));
    assertFalse(hasTag1, "Tag1 should be replaced due to mutual exclusivity");

    boolean hasTag2 =
        updatedTable.getTags().stream()
            .anyMatch(tag -> tag2.getFullyQualifiedName().equals(tag.getTagFQN()));
    assertTrue(hasTag2, "Tag2 should be present");

    // Term1 should be REPLACED by Term2 (mutually exclusive in same glossary)
    boolean hasTerm1 =
        updatedTable.getTags().stream()
            .anyMatch(tag -> term1.getFullyQualifiedName().equals(tag.getTagFQN()));
    assertFalse(hasTerm1, "Term1 should be replaced due to mutual exclusivity");

    boolean hasTerm2 =
        updatedTable.getTags().stream()
            .anyMatch(tag -> term2.getFullyQualifiedName().equals(tag.getTagFQN()));
    assertTrue(hasTerm2, "Term2 should be present");

    LOG.debug(
        "Smart replacement successful. Final tags: {}",
        updatedTable.getTags().stream().map(TagLabel::getTagFQN).toList());

    // Verify exactly 2 tags remain (tag2 and term2)
    assertEquals(
        2, updatedTable.getTags().size(), "Should have exactly 2 tags after smart replacement");

    LOG.info("test_MutualExclusivitySmartReplacement completed successfully");
  }

  /**
   * The workflow certifies tables Gold, which needs the seeded Certification.Gold tag and the
   * Certification classification as the one certifications come from. Both are server-wide, so
   * this only reads them; a class that changes the setting restores it.
   */
  private static void assertGoldCertificationIsAllowed() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    assertNotNull(client.tags().getByName("Certification.Gold"));
    Settings settings =
        MAPPER.readValue(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/system/settings/" + SettingsType.ASSET_CERTIFICATION_SETTINGS.value(),
                    null,
                    RequestOptions.builder().build()),
            Settings.class);
    assertEquals(
        "Certification",
        MAPPER
            .convertValue(settings.getConfigValue(), AssetCertificationSettings.class)
            .getAllowedClassification());
  }

  private TestEntities createTestEntities_SDK(TestNamespace ns, TestInfo test) {
    // Create database service using namespaced name
    String serviceBaseName =
        "test_db_service_" + test.getDisplayName().replaceAll("[^a-zA-Z0-9_]", "");
    CreateDatabaseService createService = createDatabaseServiceRequest(ns.prefix(serviceBaseName));
    DatabaseService localDatabaseService =
        SdkClients.adminClient().databaseServices().create(createService);
    LOG.debug("Created database service: {}", localDatabaseService.getName());

    // Create database using namespaced name
    String dbBaseName = "test_db_" + test.getDisplayName().replaceAll("[^a-zA-Z0-9_]", "");
    CreateDatabase createDatabase =
        new CreateDatabase()
            .withName(ns.prefix(dbBaseName))
            .withService(localDatabaseService.getFullyQualifiedName())
            .withDescription("Test database for workflow");
    Database localDatabase = SdkClients.adminClient().databases().create(createDatabase);
    LOG.debug("Created database: {}", localDatabase.getName());

    // Create database schema using namespaced name
    String schemaBaseName = "test_schema_" + test.getDisplayName().replaceAll("[^a-zA-Z0-9_]", "");
    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName(ns.prefix(schemaBaseName))
            .withDatabase(localDatabase.getFullyQualifiedName())
            .withDescription("Test schema for workflow");
    DatabaseSchema localDatabaseSchema =
        SdkClients.adminClient().databaseSchemas().create(createSchema);
    LOG.debug("Created database schema: {}", localDatabaseSchema.getName());

    // Create tables with varying column descriptions
    List<Table> localTestTables =
        createTablesWithVaryingDescriptions_SDK(ns, localDatabaseSchema, test);

    return new TestEntities(
        localDatabaseService, localDatabase, localDatabaseSchema, localTestTables);
  }

  private List<Table> createTablesWithVaryingDescriptions_SDK(
      TestNamespace ns, DatabaseSchema schema, TestInfo test) {
    String testName = test.getDisplayName().replaceAll("[^a-zA-Z0-9_]", "");
    List<Table> localTestTables = new ArrayList<>();

    // Table 1: All 4 columns with descriptions (should get Gold - 100%)
    List<Column> table1Columns =
        List.of(
            new Column()
                .withName("col1")
                .withDataType(ColumnDataType.STRING)
                .withDescription("Column 1 description"),
            new Column()
                .withName("col2")
                .withDataType(ColumnDataType.INT)
                .withDescription("Column 2 description"),
            new Column()
                .withName("col3")
                .withDataType(ColumnDataType.DOUBLE)
                .withDescription("Column 3 description"),
            new Column()
                .withName("col4")
                .withDataType(ColumnDataType.BOOLEAN)
                .withDescription("Column 4 description"));

    CreateTable createTable1 =
        new CreateTable()
            .withName(ns.prefix(testName + "_table1_gold"))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withDescription("Table with all column descriptions")
            .withColumns(table1Columns);
    Table table1 = SdkClients.adminClient().tables().create(createTable1);
    localTestTables.add(table1);
    LOG.debug("Created table1 (gold): {}", table1.getName());

    // Table 2: 3 columns with descriptions (should get Silver - 75%)
    List<Column> table2Columns =
        List.of(
            new Column()
                .withName("col1")
                .withDataType(ColumnDataType.STRING)
                .withDescription("Column 1 description"),
            new Column()
                .withName("col2")
                .withDataType(ColumnDataType.INT)
                .withDescription("Column 2 description"),
            new Column()
                .withName("col3")
                .withDataType(ColumnDataType.DOUBLE)
                .withDescription("Column 3 description"),
            new Column().withName("col4").withDataType(ColumnDataType.BOOLEAN) // No description
            );

    CreateTable createTable2 =
        new CreateTable()
            .withName(ns.prefix(testName + "_table2_silver"))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withDescription("Table with 3 column descriptions")
            .withColumns(table2Columns);
    Table table2 = SdkClients.adminClient().tables().create(createTable2);
    localTestTables.add(table2);
    LOG.debug("Created table2 (silver): {}", table2.getName());

    // Table 3: 2 columns with descriptions (should get Bronze - 50%)
    List<Column> table3Columns =
        List.of(
            new Column()
                .withName("col1")
                .withDataType(ColumnDataType.STRING)
                .withDescription("Column 1 description"),
            new Column()
                .withName("col2")
                .withDataType(ColumnDataType.INT)
                .withDescription("Column 2 description"),
            new Column().withName("col3").withDataType(ColumnDataType.DOUBLE), // No description
            new Column().withName("col4").withDataType(ColumnDataType.BOOLEAN) // No description
            );

    CreateTable createTable3 =
        new CreateTable()
            .withName(ns.prefix(testName + "_table3_bronze"))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withDescription("Table with 2 column descriptions")
            .withColumns(table3Columns);
    Table table3 = SdkClients.adminClient().tables().create(createTable3);
    localTestTables.add(table3);
    LOG.debug("Created table3 (bronze): {}", table3.getName());

    // Table 4: No columns with descriptions (should get Brass - 0%)
    List<Column> table4Columns =
        List.of(
            new Column().withName("col1").withDataType(ColumnDataType.STRING),
            new Column().withName("col2").withDataType(ColumnDataType.INT),
            new Column().withName("col3").withDataType(ColumnDataType.DOUBLE),
            new Column().withName("col4").withDataType(ColumnDataType.BOOLEAN));

    CreateTable createTable4 =
        new CreateTable()
            .withName(ns.prefix(testName + "_table4_brass"))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withDescription("Table with no column descriptions")
            .withColumns(table4Columns);
    Table table4 = SdkClients.adminClient().tables().create(createTable4);
    localTestTables.add(table4);
    LOG.debug("Created table4 (brass): {}", table4.getName());

    LOG.debug("Created {} test tables", localTestTables.size());
    return localTestTables;
  }

  private void createDataCompletenessWorkflow_SDK(DatabaseSchema schema) throws Exception {
    String workflowName = "DataCompletenessWorkflow";
    OpenMetadataClient client = SdkClients.adminClient();

    // Create workflow definition using SDK
    String workflowJson = buildDataCompletenessWorkflowJson(workflowName, schema);
    CreateWorkflowDefinition workflowRequest =
        MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class);

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflowRequest, RequestOptions.builder().build());

    assertNotNull(response);
    JsonNode created = MAPPER.readTree(response);
    assertTrue(created.has("id"));
    assertEquals(workflowName, created.get("name").asText());
    LOG.debug("DataCompleteness workflow created: {}", workflowName);

    waitForWorkflowDeployment(client, workflowName);
  }

  /** The batch is the tables of {@code schema}, so the run certifies only this test's tables. */
  private String buildDataCompletenessWorkflowJson(String workflowName, DatabaseSchema schema) {
    String schemaTables =
        JsonUtils.pojoToJson(
            Map.of(
                "query",
                Map.of(
                    "bool",
                    Map.of(
                        "filter",
                        List.of(
                            Map.of(
                                "term",
                                Map.of("databaseSchema.id", schema.getId().toString())))))));
    // Build a simpler workflow for testing certification assignment
    return """
        {
          "name": "%s",
          "displayName": "%s",
          "description": "Custom workflow created with Workflow Builder for SDK testing",
          "trigger": {
            "type": "periodicBatchEntity",
            "config": {
              "entityTypes": ["table"],
              "schedule": {"scheduleTimeline": "None"},
              "batchSize": 100,
              "filters": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {
              "type": "startEvent",
              "subType": "startEvent",
              "name": "start",
              "displayName": "start"
            },
            {
              "type": "automatedTask",
              "subType": "setEntityAttributeTask",
              "name": "SetCertification",
              "displayName": "Set Gold Certification",
              "config": {
                "fieldName": "certification",
                "fieldValue": "Certification.Gold"
              },
              "input": ["relatedEntity", "updatedBy"],
              "inputNamespaceMap": {
                "relatedEntity": "global",
                "updatedBy": "global"
              },
              "output": []
            },
            {
              "type": "endEvent",
              "subType": "endEvent",
              "name": "end",
              "displayName": "end"
            }
          ],
          "edges": [
            {"from": "start", "to": "SetCertification"},
            {"from": "SetCertification", "to": "end"}
          ],
          "config": {"storeStageStatus": false}
        }
        """
        .formatted(
            workflowName, workflowName, JsonUtils.pojoToJson(Map.of(Entity.TABLE, schemaTables)));
  }

  private void triggerWorkflow_SDK(TestNamespace ns, List<Table> localTestTables) throws Exception {
    String workflowName = "DataCompletenessWorkflow";
    OpenMetadataClient client = SdkClients.adminClient();

    for (Table table : localTestTables) {
      waitForEntityIndexedInSearch(client, "table_search_index", table.getFullyQualifiedName());
    }

    // Trigger the workflow using SDK with retry
    String triggerPath = BASE_PATH + "/name/" + workflowName + "/trigger";
    String response =
        executeWithDeadlockRetry(
            () -> {
              try {
                return client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.POST,
                        triggerPath,
                        new HashMap<>(),
                        RequestOptions.builder().build());
              } catch (Exception e) {
                throw new RuntimeException("Failed to trigger workflow", e);
              }
            },
            "trigger-" + workflowName);

    if (response != null && !response.trim().isEmpty()) {
      LOG.debug("Workflow triggered successfully: {}", workflowName);
    } else {
      LOG.warn("Workflow trigger response was empty or null for: {}", workflowName);
    }
  }

  private void verifyTableCertifications_SDK(List<Table> localTestTables) throws Exception {
    await()
        .atMost(Duration.ofSeconds(180))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              for (Table table : localTestTables) {
                Table updatedTable =
                    SdkClients.adminClient()
                        .tables()
                        .get(table.getId().toString(), "certification");

                if (updatedTable.getCertification() != null) {
                  LOG.debug(
                      "Table {} has certification: {}",
                      updatedTable.getName(),
                      updatedTable.getCertification().getTagLabel().getTagFQN());

                  assertEquals(
                      "Certification.Gold",
                      updatedTable.getCertification().getTagLabel().getTagFQN(),
                      "Table " + updatedTable.getName() + " should have Gold certification");
                } else {
                  LOG.warn("Table {} has no certification", updatedTable.getName());
                  fail("Table " + updatedTable.getName() + " has no certification");
                }
              }
            });

    LOG.info("Certification verification completed successfully");
  }

  /**
   * Event-based workflows start only while the system WorkflowEventConsumer subscription is
   * enabled. It is seeded enabled at startup and no test changes it, so this only reads it: a test
   * that runs next to other classes must not create or patch a system subscription.
   */
  private static void assertWorkflowEventConsumerIsActive(OpenMetadataClient client) {
    assertTrue(
        Boolean.TRUE.equals(
            client.eventSubscriptions().getByName("WorkflowEventConsumer").getEnabled()),
        "the WorkflowEventConsumer subscription must be enabled for event-based workflows to run");
  }

  /**
   * An approval task is assigned to the table's owner and to the workflow's candidates, named as
   * users or as a team whose members are assigned one by one. An update supersedes the task with
   * one for the same assignees, and the owner can approve it.
   */
  @ParameterizedTest(name = "candidates named as {0}")
  @ValueSource(strings = {"users", "team"})
  void test_WorkflowWithReviewersOwnersCandidates(String candidatesAs, TestNamespace ns)
      throws Exception {

    OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);

    // Step 1: Create test users (2 candidates + 1 owner)
    String uniqueSuffix = String.valueOf(System.currentTimeMillis());

    CreateUser createCandidate1 =
        new CreateUser()
            .withName("candidate1_" + uniqueSuffix)
            .withEmail("candidate1_" + uniqueSuffix + "@example.com")
            .withDisplayName("Test Candidate 1");
    User candidate1 = client.users().create(createCandidate1);

    CreateUser createCandidate2 =
        new CreateUser()
            .withName("candidate2_" + uniqueSuffix)
            .withEmail("candidate2_" + uniqueSuffix + "@example.com")
            .withDisplayName("Test Candidate 2");
    User candidate2 = client.users().create(createCandidate2);

    CreateUser createOwner =
        new CreateUser()
            .withName("tableowner_" + uniqueSuffix)
            .withEmail("tableowner_" + uniqueSuffix + "@example.com")
            .withDisplayName("Test Table Owner");
    User ownerUser = client.users().create(createOwner);

    // Step 2: Name the candidates as the two users, or as a team of the two
    boolean asTeam = "team".equals(candidatesAs);
    Team approvalTeam =
        asTeam
            ? client
                .teams()
                .create(
                    new CreateTeam()
                        .withName("approval_team_" + uniqueSuffix)
                        .withDisplayName("Approval Team")
                        .withTeamType(CreateTeam.TeamType.GROUP)
                        .withUsers(List.of(candidate1.getId(), candidate2.getId()))
                        .withDescription("Team for workflow approval testing"))
            : null;
    List<EntityReference> candidates =
        asTeam
            ? List.of(approvalTeam.getEntityReference())
            : List.of(candidate1.getEntityReference(), candidate2.getEntityReference());
    String candidatesJson =
        candidates.stream()
            .map(
                candidate ->
                    """
                    {"id": "%s", "type": "%s", "fullyQualifiedName": "%s", "name": "%s"}"""
                        .formatted(
                            candidate.getId(),
                            candidate.getType(),
                            candidate.getFullyQualifiedName(),
                            candidate.getName()))
            .collect(Collectors.joining(", ", "[", "]"));

    // Step 3: Create database infrastructure

    CreateDatabaseService createDbService =
        new CreateDatabaseService()
            .withName(ns.prefix("test-db-service-" + candidatesAs))
            .withServiceType(DatabaseServiceType.Mysql)
            .withConnection(
                new DatabaseConnection()
                    .withConfig(
                        new MysqlConnection()
                            .withHostPort("localhost:3306")
                            .withUsername("test")
                            .withAuthType(new basicAuth().withPassword("test"))));

    DatabaseService dbService = client.databaseServices().create(createDbService);

    CreateDatabase createDb =
        new CreateDatabase()
            .withName(ns.prefix("test-database-" + candidatesAs))
            .withService(dbService.getFullyQualifiedName())
            .withDescription("Test database for workflow assignment testing");
    Database database = client.databases().create(createDb);

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName(ns.prefix("test-schema-" + candidatesAs))
            .withDatabase(database.getFullyQualifiedName())
            .withDescription("Test schema for workflow assignment testing");
    DatabaseSchema dbSchema = client.databaseSchemas().create(createSchema);

    // Step 4: Create the workflow with owners and candidates assignment

    String workflowJson =
        """
            {
              "name": "%s",
              "displayName": "Comprehensive Assignment Test Workflow",
              "description": "Workflow testing reviewers, owners, and candidates assignment",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created", "Updated"],
                  "exclude": ["reviewers"],
                  "filter": %s
                },
                "output": ["relatedEntity", "updatedBy"]
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "ApproveTable",
                  "displayName": "Approve Table",
                  "type": "userTask",
                  "subType": "userApprovalTask",
                  "config": {
                    "assignees": {
                      "addReviewers": true,
                      "addOwners": true,
                      "candidates": %s
                    },
                    "approvalThreshold": 1,
                    "rejectionThreshold": 1
                  },
                  "input": ["relatedEntity"],
                  "inputNamespaceMap": {
                    "relatedEntity": "global"
                  },
                  "output": ["result"],
                  "branches": ["true", "false"]
                },
                {
                  "name": "endApproved",
                  "displayName": "End Approved",
                  "type": "endEvent",
                  "subType": "endEvent"
                },
                {
                  "name": "endRejected",
                  "displayName": "End Rejected",
                  "type": "endEvent",
                  "subType": "endEvent"
                }
              ],
              "edges": [
                {"from": "start", "to": "ApproveTable"},
                {"from": "ApproveTable", "to": "endApproved", "condition": "approve"},
                {"from": "ApproveTable", "to": "endRejected", "condition": "reject"}
              ],
              "config": {"storeStageStatus": false}
            }
            """
            .formatted(
                "TableApprovalWorkflow_" + uniqueSuffix,
                ownEntitiesFilterJson(Entity.TABLE, dbSchema.getFullyQualifiedName() + "."),
                candidatesJson);

    CreateWorkflowDefinition comprehensiveWorkflow =
        JsonUtils.readValue(workflowJson, CreateWorkflowDefinition.class);

    String workflowResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                BASE_PATH,
                comprehensiveWorkflow,
                RequestOptions.builder().build());

    JsonNode workflowCreated = MAPPER.readTree(workflowResponse);
    String workflowId = workflowCreated.get("id").asText();

    trackWorkflowFromJson(workflowCreated);
    waitForWorkflowDeployment(client, "TableApprovalWorkflow_" + uniqueSuffix);

    // Step 4: Create the table once the workflow is deployed, so its creation event starts a run

    CreateTable createTable =
        new CreateTable()
            .withName(ns.prefix("test_approval_table-" + candidatesAs))
            .withDatabaseSchema(dbSchema.getFullyQualifiedName())
            .withDescription("Test table for comprehensive workflow assignment testing")
            .withOwners(List.of(ownerUser.getEntityReference()))
            .withColumns(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.INT),
                    new Column().withName("name").withDataType(ColumnDataType.STRING),
                    new Column().withName("created_date").withDataType(ColumnDataType.DATETIME)));

    Table testTable = client.tables().create(createTable);

    // Step 5: Wait for initial workflow processing (table creation event)
    String tableFqn = testTable.getFullyQualifiedName();
    List<String> expectedAssignees =
        Stream.of(ownerUser.getName(), candidate1.getName(), candidate2.getName())
            .sorted()
            .toList();
    // Multiple workflows may create tasks; wait for the one assigned to the owner and candidates.
    Task approvalTask = awaitApprovalTaskWithAssignees(client, tableFqn, expectedAssignees);

    assertNotNull(approvalTask.getAbout(), "Task should have an about reference");
    assertEquals(
        tableFqn,
        approvalTask.getAbout().getFullyQualifiedName(),
        "Task should reference the test table");

    // Step 7: Update table to trigger workflow again

    String tablePatchJson =
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"Updated description for workflow testing\"}]";
    JsonNode tablePatch = MAPPER.readTree(tablePatchJson);
    client.tables().patch(testTable.getId(), tablePatch);

    Task currentTask =
        awaitSupersedingApprovalTask(client, tableFqn, expectedAssignees, approvalTask);

    // Step 8: Verify no duplicate task created for update event
    ListResponse<Task> updatedTasks = listOpenApprovalTasks(client, tableFqn);
    long matchingTaskCount =
        updatedTasks.getData().stream()
            .filter(
                t ->
                    t.getAssignees() != null
                        && t.getAssignees().size() == 3
                        && t.getAssignees().stream()
                            .map(EntityReference::getName)
                            .sorted()
                            .toList()
                            .equals(expectedAssignees))
            .count();
    assertEquals(
        1,
        matchingTaskCount,
        "Should still have exactly 1 approval task with our assignees (no duplicates after update)");

    // Step 9: Resolve the approval task to test workflow progression
    ResolveTask resolveTaskV2 = new ResolveTask().withResolutionType(TaskResolutionType.Approved);

    OpenMetadataClient ownerClient =
        SdkClients.createClient(ownerUser.getName(), ownerUser.getEmail(), new String[] {});
    ownerClient.tasks().resolve(currentTask.getId().toString(), resolveTaskV2);

    // Verify task status changed to Approved
    awaitApprovedApprovalTask(client, tableFqn);

    // Step 11: Cleanup

    // Delete workflow
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            BASE_PATH + "/" + workflowId,
            null,
            RequestOptions.builder().build());

    // Delete test entities
    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    client.tables().delete(testTable.getId().toString(), params);
    client.databaseSchemas().delete(dbSchema.getId().toString(), params);
    client.databases().delete(database.getId().toString(), params);
    client.databaseServices().delete(dbService.getId().toString(), params);

    // Delete test users
    client.users().delete(candidate1.getId().toString(), params);
    client.users().delete(candidate2.getId().toString(), params);
    client.users().delete(ownerUser.getId().toString(), params);
    if (asTeam) {
      client.teams().delete(approvalTeam.getId().toString(), params);
    }
  }

  @Test
  void test_WorkflowApprovalThresholdReturnsOpenTaskUntilThresholdIsMet(TestNamespace ns)
      throws Exception {
    LOG.info("Starting test_WorkflowApprovalThresholdReturnsOpenTaskUntilThresholdIsMet");

    OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);

    String uniqueSuffix = String.valueOf(System.currentTimeMillis());
    String workflowName = "ThresholdApprovalWorkflow_" + uniqueSuffix;

    CreateUser createCandidate1 =
        new CreateUser()
            .withName("thresholdcandidate1_" + uniqueSuffix)
            .withEmail("thresholdcandidate1_" + uniqueSuffix + "@example.com")
            .withDisplayName("Threshold Candidate 1");
    User candidate1 = client.users().create(createCandidate1);

    CreateUser createCandidate2 =
        new CreateUser()
            .withName("thresholdcandidate2_" + uniqueSuffix)
            .withEmail("thresholdcandidate2_" + uniqueSuffix + "@example.com")
            .withDisplayName("Threshold Candidate 2");
    User candidate2 = client.users().create(createCandidate2);

    CreateDatabaseService createDbService =
        new CreateDatabaseService()
            .withName(ns.prefix("threshold-db-service"))
            .withServiceType(DatabaseServiceType.Mysql)
            .withConnection(
                new DatabaseConnection()
                    .withConfig(
                        new MysqlConnection()
                            .withHostPort("localhost:3306")
                            .withUsername("test")
                            .withAuthType(new basicAuth().withPassword("test"))));
    DatabaseService dbService = client.databaseServices().create(createDbService);

    CreateDatabase createDb =
        new CreateDatabase()
            .withName(ns.prefix("threshold-database"))
            .withService(dbService.getFullyQualifiedName())
            .withDescription("Threshold approval workflow database");
    Database database = client.databases().create(createDb);

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName(ns.prefix("threshold-schema"))
            .withDatabase(database.getFullyQualifiedName())
            .withDescription("Threshold approval workflow schema");
    DatabaseSchema dbSchema = client.databaseSchemas().create(createSchema);

    CreateTable createTable =
        new CreateTable()
            .withName(ns.prefix("threshold_approval_table"))
            .withDatabaseSchema(dbSchema.getFullyQualifiedName())
            .withDescription("Table used for threshold approval workflow test")
            .withColumns(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.INT),
                    new Column().withName("name").withDataType(ColumnDataType.STRING)));

    String workflowJson =
        """
            {
              "name": "%s",
              "displayName": "Threshold Approval Workflow",
              "description": "Workflow that requires two approvals before closing the task",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created"],
                  "filter": %s
                },
                "output": ["relatedEntity"]
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "ApproveTable",
                  "displayName": "Approve Table",
                  "type": "userTask",
                  "subType": "userApprovalTask",
                  "config": {
                    "assignees": {
                      "addReviewers": false,
                      "addOwners": false,
                      "candidates": [
                        {
                          "id": "%s",
                          "type": "user",
                          "fullyQualifiedName": "%s",
                          "name": "%s"
                        },
                        {
                          "id": "%s",
                          "type": "user",
                          "fullyQualifiedName": "%s",
                          "name": "%s"
                        }
                      ]
                    },
                    "approvalThreshold": 2,
                    "rejectionThreshold": 1
                  },
                  "input": ["relatedEntity"],
                  "inputNamespaceMap": {
                    "relatedEntity": "global"
                  },
                  "output": ["result"],
                  "branches": ["true", "false"]
                },
                {
                  "name": "endApproved",
                  "displayName": "End Approved",
                  "type": "endEvent",
                  "subType": "endEvent"
                },
                {
                  "name": "endRejected",
                  "displayName": "End Rejected",
                  "type": "endEvent",
                  "subType": "endEvent"
                }
              ],
              "edges": [
                {"from": "start", "to": "ApproveTable"},
                {"from": "ApproveTable", "to": "endApproved", "condition": "approve"},
                {"from": "ApproveTable", "to": "endRejected", "condition": "reject"}
              ]
            }
            """
            .formatted(
                workflowName,
                ownEntitiesFilterJson(Entity.TABLE, dbSchema.getFullyQualifiedName() + "."),
                candidate1.getId(),
                candidate1.getFullyQualifiedName(),
                candidate1.getName(),
                candidate2.getId(),
                candidate2.getFullyQualifiedName(),
                candidate2.getName());

    CreateWorkflowDefinition thresholdWorkflow =
        JsonUtils.readValue(workflowJson, CreateWorkflowDefinition.class);

    String workflowResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, thresholdWorkflow, RequestOptions.builder().build());

    JsonNode workflowCreated = MAPPER.readTree(workflowResponse);
    String workflowId = workflowCreated.get("id").asText();

    waitForWorkflowDeployment(client, workflowName);

    Table testTable = client.tables().create(createTable);
    String tableFqn = testTable.getFullyQualifiedName();
    await()
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(2))
        .until(
            () ->
                listOpenApprovalTasks(client, tableFqn).getData().stream()
                    .anyMatch(
                        task ->
                            task.getAssignees() != null
                                && task.getAssignees().size() == 2
                                && task.getAssignees().stream()
                                    .map(EntityReference::getName)
                                    .sorted()
                                    .toList()
                                    .equals(
                                        Stream.of(candidate1.getName(), candidate2.getName())
                                            .sorted()
                                            .toList())));

    Task approvalTask =
        listOpenApprovalTasks(client, tableFqn).getData().stream()
            .filter(
                task ->
                    task.getAssignees() != null
                        && task.getAssignees().size() == 2
                        && task.getAssignees().stream()
                            .map(EntityReference::getName)
                            .sorted()
                            .toList()
                            .equals(
                                Stream.of(candidate1.getName(), candidate2.getName())
                                    .sorted()
                                    .toList()))
            .findFirst()
            .orElseThrow();

    OpenMetadataClient candidate1Client =
        SdkClients.createClient(candidate1.getName(), candidate1.getEmail(), new String[] {});
    ResolveTask resolveApproval =
        new ResolveTask().withResolutionType(TaskResolutionType.Approved).withComment("First vote");

    Task intermediateTask =
        candidate1Client.tasks().resolve(approvalTask.getId().toString(), resolveApproval);

    assertEquals(
        TaskEntityStatus.Open,
        intermediateTask.getStatus(),
        "First approval should return the refreshed task in open state");
    assertEquals(1, intermediateTask.getReviewVotes().size());
    assertEquals("First vote", intermediateTask.getReviewVotes().getFirst().getComment());
    assertEquals(
        candidate1.getId(), intermediateTask.getReviewVotes().getFirst().getVoter().getId());
    assertNotNull(intermediateTask.getAssignees(), "Intermediate task should retain assignees");
    assertEquals(
        1,
        intermediateTask.getAssignees().size(),
        "The approving user should be removed from remaining assignees");
    assertEquals(
        candidate2.getName(),
        intermediateTask.getAssignees().get(0).getName(),
        "The remaining assignee should still need to approve");
    assertThrows(
        Exception.class,
        () -> candidate1Client.tasks().resolve(approvalTask.getId().toString(), resolveApproval),
        "The pruned approver should no longer be able to resolve the task a second time");

    OpenMetadataClient candidate2Client =
        SdkClients.createClient(candidate2.getName(), candidate2.getEmail(), new String[] {});
    Task resolvedTask =
        candidate2Client
            .tasks()
            .resolve(approvalTask.getId().toString(), resolveApproval.withComment("Final vote"));

    assertEquals(
        TaskEntityStatus.Approved,
        resolvedTask.getStatus(),
        "Task should resolve only after the approval threshold is met");
    assertEquals(2, resolvedTask.getReviewVotes().size());
    assertEquals(
        intermediateTask.getReviewVotes().getFirst(), resolvedTask.getReviewVotes().getFirst());
    assertEquals(
        List.of("First vote", "Final vote"),
        resolvedTask.getReviewVotes().stream().map(vote -> vote.getComment()).toList());
    assertEquals(candidate2.getId(), resolvedTask.getReviewVotes().getLast().getVoter().getId());

    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    client.workflowDefinitions().delete(workflowId);
    client.tables().delete(testTable.getId().toString(), params);
    client.databaseSchemas().delete(dbSchema.getId().toString(), params);
    client.databases().delete(database.getId().toString(), params);
    client.databaseServices().delete(dbService.getId().toString(), params);
    client.users().delete(candidate1.getId().toString(), params);
    client.users().delete(candidate2.getId().toString(), params);
  }

  /**
   * A trigger that includes one field opens an approval task when an update changes it, and a
   * second change of the same field leaves one open task. Rows: the table's tags, or its domains.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"tags", "domains"})
  void test_TagChangeApprovalWithIncludeFields(String includedField, TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);

    String uniqueSuffix = String.valueOf(System.currentTimeMillis());
    User ownerUser =
        ns.trackRoot(
            Entity.USER,
            client
                .users()
                .create(
                    new CreateUser()
                        .withName(includedField + "owner_" + uniqueSuffix)
                        .withEmail(includedField + "owner_" + uniqueSuffix + "@example.com")
                        .withDisplayName("Include Fields Test Owner")));

    DatabaseService service =
        ns.trackRoot(
            Entity.DATABASE_SERVICE,
            client
                .databaseServices()
                .create(
                    createDatabaseServiceRequest(ns.prefix(includedField + "_approval_service"))));
    Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName("approval_db")
                    .withService(service.getFullyQualifiedName()));
    DatabaseSchema schema =
        client
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName("approval_schema")
                    .withDatabase(database.getFullyQualifiedName()));
    Table table =
        client
            .tables()
            .create(
                new CreateTable()
                    .withName("approval_table")
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withOwners(List.of(ownerUser.getEntityReference()))
                    .withColumns(
                        List.of(
                            new Column().withName("id").withDataType(ColumnDataType.INT),
                            new Column().withName("data").withDataType(ColumnDataType.STRING))));

    // The two values the field is changed to, one after the other.
    List<String> changes;
    if ("tags".equals(includedField)) {
      Classification classification =
          client
              .classifications()
              .create(
                  new CreateClassification()
                      .withName(ns.shortPrefix("Confidentiality"))
                      .withDisplayName("Confidentiality Tags")
                      .withDescription("Classification for confidentiality levels"));
      ns.trackRoot(Entity.CLASSIFICATION, classification);
      Tag privateTag =
          client
              .tags()
              .create(
                  new CreateTag()
                      .withName("Private")
                      .withClassification(classification.getFullyQualifiedName())
                      .withDescription("Private data tag"));
      Tag publicTag =
          client
              .tags()
              .create(
                  new CreateTag()
                      .withName("Public")
                      .withClassification(classification.getFullyQualifiedName())
                      .withDescription("Public data tag"));
      String tagPatch =
          "[{\"op\":\"%s\",\"path\":\"/tags\",\"value\":[{\"tagFQN\":\"%s\",\"source\":\"Classification\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}]}]";
      changes =
          List.of(
              tagPatch.formatted("add", privateTag.getFullyQualifiedName()),
              tagPatch.formatted("replace", publicTag.getFullyQualifiedName()));
    } else {
      Domain finance = createConsumerDomain(ns.prefix("FinanceDomain"), "Finance Domain");
      Domain marketing = createConsumerDomain(ns.prefix("MarketingDomain"), "Marketing Domain");
      ns.trackRoot(Entity.DOMAIN, finance);
      ns.trackRoot(Entity.DOMAIN, marketing);
      String domainPatch =
          "[{\"op\":\"%s\",\"path\":\"/domains\",\"value\":[{\"id\":\"%s\",\"type\":\"domain\",\"name\":\"%s\",\"fullyQualifiedName\":\"%s\"}]}]";
      changes =
          List.of(
              domainPatch.formatted(
                  "add", finance.getId(), finance.getName(), finance.getFullyQualifiedName()),
              domainPatch.formatted(
                  "replace",
                  marketing.getId(),
                  marketing.getName(),
                  marketing.getFullyQualifiedName()));
    }

    String workflowName = includedField + "ApprovalWorkflow" + ns.uniqueShortId();
    String workflowJson =
        """
        {
          "name": "%s",
          "displayName": "Include Fields Change Approval",
          "description": "Workflow to approve changes of one field",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "entityTypes": ["table"],
              "events": ["Updated"],
              "exclude": [],
              "include": ["%s"],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"name": "start", "type": "startEvent", "subType": "startEvent"},
            {"name": "ApproveChange", "displayName": "Approve Change", "type": "userTask",
             "subType": "userApprovalTask",
             "config": {"assignees": {"addReviewers": false, "addOwners": true, "candidates": []},
                        "approvalThreshold": 1, "rejectionThreshold": 1},
             "input": ["relatedEntity"], "inputNamespaceMap": {"relatedEntity": "global"}},
            {"name": "ApprovedEnd", "type": "endEvent", "subType": "endEvent"},
            {"name": "RejectedEnd", "type": "endEvent", "subType": "endEvent"}
          ],
          "edges": [
            {"from": "start", "to": "ApproveChange"},
            {"from": "ApproveChange", "to": "ApprovedEnd", "condition": "true"},
            {"from": "ApproveChange", "to": "RejectedEnd", "condition": "false"}
          ]
        }
        """
            .formatted(
                workflowName,
                includedField,
                ownEntitiesFilterJson(Entity.TABLE, service.getFullyQualifiedName() + "."));
    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class),
                RequestOptions.builder().build());
    JsonNode created = MAPPER.readTree(createResponse);
    assertTrue(created.has("id"));
    trackWorkflowFromJson(created);

    JsonNode workflow =
        MAPPER.readTree(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    BASE_PATH + "/" + created.get("id").asText(),
                    null,
                    RequestOptions.builder().build()));
    assertTrue(workflow.get("trigger").get("config").has("include"));
    JsonNode includeArray = workflow.get("trigger").get("config").get("include");
    assertTrue(includeArray.isArray());
    assertEquals(includedField, includeArray.get(0).asText());

    waitForWorkflowDeployment(client, workflowName);

    String tableFqn = table.getFullyQualifiedName();
    client.tables().patch(table.getId(), MAPPER.readTree(changes.get(0)));
    awaitOpenApprovalTaskCount(client, tableFqn, 1);

    client.tables().patch(table.getId(), MAPPER.readTree(changes.get(1)));
    await()
        .atMost(Duration.ofSeconds(10))
        .pollInterval(Duration.ofSeconds(1))
        .pollDelay(Duration.ofSeconds(3))
        .untilAsserted(
            () ->
                assertEquals(
                    1,
                    listOpenApprovalTasks(client, tableFqn).getData().size(),
                    "Should still have only 1 open approval task after the second change"));

    safeDeleteWorkflow(client, workflowName);
  }

  private static Domain createConsumerDomain(String name, String displayName) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(name)
                .withDisplayName(displayName)
                .withDescription(displayName + " data")
                .withDomainType(CreateDomain.DomainType.CONSUMER_ALIGNED));
  }

  @Test
  void test_CheckChangeDescriptionTask(TestNamespace ns) throws Exception {
    LOG.info("Starting test_CheckChangeDescriptionTask");
    OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);
    String uniqueSuffix = String.valueOf(System.currentTimeMillis());

    // Step 1: Create 2 user clients as owners
    LOG.debug("Creating test users for database schema ownership");
    CreateUser createOwner1 =
        new CreateUser()
            .withName("schema_owner1_" + uniqueSuffix)
            .withEmail("schema_owner1_" + uniqueSuffix + "@example.com")
            .withDisplayName("Schema Owner 1");
    User owner1 = client.users().create(createOwner1);
    LOG.debug("Created owner user 1: {}", owner1.getName());

    CreateUser createOwner2 =
        new CreateUser()
            .withName("schema_owner2_" + uniqueSuffix)
            .withEmail("schema_owner2_" + uniqueSuffix + "@example.com")
            .withDisplayName("Schema Owner 2");
    User owner2 = client.users().create(createOwner2);
    LOG.debug("Created owner user 2: {}", owner2.getName());

    // Step 2: Create database service, database, and 2 database schemas
    LOG.debug("Creating database infrastructure");
    CreateDatabaseService createDbService =
        new CreateDatabaseService()
            .withName(ns.prefix("test-db-service-change-desc"))
            .withServiceType(DatabaseServiceType.Mysql)
            .withConnection(
                new DatabaseConnection()
                    .withConfig(
                        new MysqlConnection()
                            .withHostPort("localhost:3306")
                            .withUsername("test")
                            .withAuthType(new basicAuth().withPassword("test"))));
    DatabaseService dbService = client.databaseServices().create(createDbService);
    LOG.debug("Created database service: {}", dbService.getName());

    CreateDatabase createDb =
        new CreateDatabase()
            .withName(ns.prefix("test-database-change-desc"))
            .withService(dbService.getFullyQualifiedName())
            .withDescription("Test database for checkChangeDescriptionTask testing");
    Database database = client.databases().create(createDb);
    LOG.debug("Created database: {}", database.getName());

    CreateDatabaseSchema createSchema1 =
        new CreateDatabaseSchema()
            .withName(ns.prefix("test-schema1"))
            .withDatabase(database.getFullyQualifiedName())
            .withDescription("Test schema 1 for change description testing")
            .withOwners(List.of(owner1.getEntityReference()));
    DatabaseSchema dbSchema1 = client.databaseSchemas().create(createSchema1);
    LOG.debug(
        "Created database schema 1: {} with owner: {}", dbSchema1.getName(), owner1.getName());

    CreateDatabaseSchema createSchema2 =
        new CreateDatabaseSchema()
            .withName(ns.prefix("test-schema2"))
            .withDatabase(database.getFullyQualifiedName())
            .withDescription("Test schema 2 for change description testing")
            .withOwners(List.of(owner2.getEntityReference()));
    DatabaseSchema dbSchema2 = client.databaseSchemas().create(createSchema2);
    LOG.debug(
        "Created database schema 2: {} with owner: {}", dbSchema2.getName(), owner2.getName());

    // Step 3: Create Finance and Business domains
    LOG.debug("Creating test domains");
    CreateDomain createFinanceDomain =
        new CreateDomain()
            .withName(ns.prefix("Finance"))
            .withDescription("Finance domain for testing")
            .withDomainType(CreateDomain.DomainType.CONSUMER_ALIGNED);
    Domain financeDomain = client.domains().create(createFinanceDomain);
    LOG.debug("Created Finance domain: {}", financeDomain.getName());

    CreateDomain createBusinessDomain =
        new CreateDomain()
            .withName(ns.prefix("Business"))
            .withDescription("Business domain for testing")
            .withDomainType(CreateDomain.DomainType.CONSUMER_ALIGNED);
    Domain businessDomain = client.domains().create(createBusinessDomain);
    LOG.debug("Created Business domain: {}", businessDomain.getName());

    // Step 4: Get existing PII tags (PII.Sensitive and PII.None should already exist)
    Tag piiSensitiveTag;
    Tag piiNoneTag;
    try {
      piiSensitiveTag = client.tags().getByName("PII.Sensitive");
      piiNoneTag = client.tags().getByName("PII.None");
      LOG.debug("Found existing PII tags: PII.Sensitive and PII.None");
    } catch (Exception e) {
      LOG.error("Failed to find existing PII tags. They should exist in the system.", e);
      throw new RuntimeException("PII tags not found", e);
    }

    // Step 5: Create workflow with checkChangeDescriptionTask and static name
    String workflowName = "CheckChangeDescriptionWorkflow";
    LOG.debug("Creating workflow: {}", workflowName);
    String workflowJson =
        """
        {
          "name": "%s",
          "displayName": "Check Change Description Workflow",
          "description": "Workflow that checks change description for tags or domains changes",
          "type": "eventBasedEntity",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "events": ["Updated"],
              "entityTypes": ["databaseSchema"],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {
              "name": "start",
              "type": "startEvent",
              "subType": "startEvent"
            },
            {
              "name": "checkChangeDesc",
              "type": "automatedTask",
              "subType": "checkChangeDescriptionTask",
              "displayName": "Check Tags or Domains Changed",
              "config": {
                "condition": "OR",
                "rules": {
                  "tags": ["PII.Sensitive", "PII.None"],
                  "domains": ["Finance"]
                }
              },
              "input": ["relatedEntity"],
              "inputNamespaceMap": {
                "relatedEntity": "global"
              },
              "branches": ["true", "false"]
            },
            {
              "name": "userApproval",
              "type": "userTask",
              "subType": "userApprovalTask",
              "displayName": "Approve Changes",
              "input": ["relatedEntity"],
              "output": ["updatedBy"],
              "branches": ["true", "false"],
              "config": {
                "assignees": {
                  "addReviewers": true,
                  "addOwners": true,
                  "candidates": []
                },
                "approvalThreshold": 1,
                "rejectionThreshold": 1
              },
              "inputNamespaceMap": {
                "relatedEntity": "global"
              }
            },
            {
              "name": "setApproved",
              "type": "automatedTask",
              "subType": "setEntityAttributeTask",
              "displayName": "Set Status to Approved",
              "config": {
                "fieldName": "status",
                "fieldValue": "Approved"
              },
              "input": ["relatedEntity", "updatedBy"],
              "inputNamespaceMap": {
                "relatedEntity": "global",
                "updatedBy": "userApproval"
              }
            },
            {
              "name": "setRejected",
              "type": "automatedTask",
              "subType": "setEntityAttributeTask",
              "displayName": "Set Status to Rejected",
              "config": {
                "fieldName": "status",
                "fieldValue": "Rejected"
              },
              "input": ["relatedEntity", "updatedBy"],
              "inputNamespaceMap": {
                "relatedEntity": "global",
                "updatedBy": "userApproval"
              }
            },
            {
              "name": "setDraft",
              "type": "automatedTask",
              "subType": "setEntityAttributeTask",
              "displayName": "Set Status to Draft",
              "config": {
                "fieldName": "status",
                "fieldValue": "Draft"
              },
              "input": ["relatedEntity", "updatedBy"],
              "inputNamespaceMap": {
                "relatedEntity": "global",
                "updatedBy": "global"
              }
            },
            {
              "name": "end",
              "type": "endEvent",
              "subType": "endEvent"
            }
          ],
          "edges": [
            {
              "from": "start",
              "to": "checkChangeDesc"
            },
            {
              "from": "checkChangeDesc",
              "to": "userApproval",
              "condition": "true"
            },
            {
              "from": "checkChangeDesc",
              "to": "setDraft",
              "condition": "false"
            },
            {
              "from": "userApproval",
              "to": "setApproved",
              "condition": "approve"
            },
            {
              "from": "userApproval",
              "to": "setRejected",
              "condition": "reject"
            },
            {
              "from": "setApproved",
              "to": "end"
            },
            {
              "from": "setRejected",
              "to": "end"
            },
            {
              "from": "setDraft",
              "to": "end"
            }
          ]
        }
        """
            .formatted(
                workflowName,
                ownEntitiesFilterJson(
                    Entity.DATABASE_SCHEMA, database.getFullyQualifiedName() + "."));

    CreateWorkflowDefinition workflowRequest =
        MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class);
    WorkflowDefinition workflow = client.workflowDefinitions().create(workflowRequest);
    LOG.debug("Created workflow: {}", workflow.getName());

    // Wait for workflow to be deployed
    waitForWorkflowDeployment(client, workflowName);
    LOG.debug("✓ Workflow deployed successfully");

    // Step 6: Update dbSchema1 with Finance domain and verify task creation
    LOG.info("Testing Finance domain update on dbSchema1");
    String schema1Fqn = dbSchema1.getFullyQualifiedName();

    String domainPatchJson =
        String.format(
            """
        [
          {
            "op": "add",
            "path": "/domains",
            "value": [
              {
                "id": "%s",
                "type": "domain",
                "name": "%s",
                "fullyQualifiedName": "%s"
              }
            ]
          }
        ]
        """,
            financeDomain.getId(), financeDomain.getName(), financeDomain.getFullyQualifiedName());

    JsonNode domainPatch = MAPPER.readTree(domainPatchJson);
    client.databaseSchemas().patch(dbSchema1.getId(), domainPatch);
    LOG.debug("Updated dbSchema1 with Finance domain");

    // Verify task creation for Finance domain
    await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .until(
            () -> {
              try {
                ListResponse<Task> tasks = listOpenApprovalTasks(client, schema1Fqn);
                boolean hasTask = !tasks.getData().isEmpty();
                if (hasTask) {
                  LOG.debug("✓ Found task for Finance domain change");
                }
                return hasTask;
              } catch (Exception e) {
                LOG.debug("Waiting for task creation: {}", e.getMessage());
                return false;
              }
            });

    ListResponse<Task> financeTasks = listOpenApprovalTasks(client, schema1Fqn);
    assertFalse(financeTasks.getData().isEmpty(), "Should have approval task for Finance domain");
    Task financeTask = financeTasks.getData().getFirst();
    LOG.debug("Found Finance domain task: {}", financeTask.getId());

    // Step 7: Approve the Finance domain task
    LOG.info("Approving Finance domain task");
    OpenMetadataClient owner1Client =
        SdkClients.createClient(owner1.getName(), owner1.getEmail(), new String[] {});
    ResolveTask resolveFinanceTask =
        new ResolveTask().withResolutionType(TaskResolutionType.Approved);
    owner1Client.tasks().resolve(financeTask.getId().toString(), resolveFinanceTask);
    LOG.debug("✓ Resolved Finance domain task");

    // Step 8: Update dbSchema1 with PII.Sensitive tag and verify task creation
    LOG.info("Testing PII.Sensitive tag update on dbSchema1");
    String tagPatchJson =
        String.format(
            """
        [
          {
            "op": "add",
            "path": "/tags",
            "value": [
              {
                "tagFQN": "%s",
                "source": "Classification",
                "labelType": "Manual",
                "state": "Confirmed"
              }
            ]
          }
        ]
        """,
            piiSensitiveTag.getFullyQualifiedName());

    JsonNode tagPatch = MAPPER.readTree(tagPatchJson);
    client.databaseSchemas().patch(dbSchema1.getId(), tagPatch);
    LOG.debug("Updated dbSchema1 with PII.Sensitive tag");

    // Verify task creation for PII.Sensitive tag
    await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .until(
            () -> {
              try {
                ListResponse<Task> tasks = listOpenApprovalTasks(client, schema1Fqn);
                boolean hasNewTask = !tasks.getData().isEmpty();
                if (hasNewTask) {
                  LOG.debug("✓ Found task for PII.Sensitive tag change");
                }
                return hasNewTask;
              } catch (Exception e) {
                LOG.debug("Waiting for PII tag task creation: {}", e.getMessage());
                return false;
              }
            });

    ListResponse<Task> piiTasks = listOpenApprovalTasks(client, schema1Fqn);
    assertFalse(piiTasks.getData().isEmpty(), "Should have approval task for PII.Sensitive tag");
    Task piiTask = piiTasks.getData().getFirst();
    LOG.debug("Found PII.Sensitive tag task: {}", piiTask.getId());

    // Step 9: Resolve the PII.Sensitive tag task
    LOG.info("Resolving PII.Sensitive tag task");
    ResolveTask resolvePiiTask = new ResolveTask().withResolutionType(TaskResolutionType.Approved);
    owner1Client.tasks().resolve(piiTask.getId().toString(), resolvePiiTask);
    LOG.debug("✓ Resolved PII.Sensitive tag task");

    // Step 10: Update dbSchema2 with PII.NonSensitive tag, verify NO tasks created
    LOG.info("Testing PII.NonSensitive tag update on dbSchema2 - should NOT create task");
    String schema2Fqn = dbSchema2.getFullyQualifiedName();

    // Create a tag that's not in the include list
    CreateClassification createTestClassification =
        new CreateClassification()
            .withName(ns.prefix("TestClassification"))
            .withDescription("Test classification for negative testing");
    Classification testClassification = client.classifications().create(createTestClassification);

    CreateTag createNonSensitiveTag =
        new CreateTag()
            .withName("NonSensitive")
            .withClassification(testClassification.getFullyQualifiedName())
            .withDescription("Non-sensitive tag for negative testing");
    Tag nonSensitiveTag = client.tags().create(createNonSensitiveTag);

    String nonSensitiveTagPatchJson =
        String.format(
            """
        [
          {
            "op": "add",
            "path": "/tags",
            "value": [
              {
                "tagFQN": "%s",
                "source": "Classification",
                "labelType": "Manual",
                "state": "Confirmed"
              }
            ]
          }
        ]
        """,
            nonSensitiveTag.getFullyQualifiedName());

    JsonNode nonSensitiveTagPatch = MAPPER.readTree(nonSensitiveTagPatchJson);
    client.databaseSchemas().patch(dbSchema2.getId(), nonSensitiveTagPatch);
    LOG.debug("Updated dbSchema2 with non-included tag");

    // Wait and verify NO task is created for non-included tag
    await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              ListResponse<Task> tasks = listOpenApprovalTasks(client, schema2Fqn);
              assertTrue(tasks.getData().isEmpty(), "Should NOT have task for non-included tag");
            });
    LOG.debug("✓ Confirmed no task created for non-included tag");

    // Step 11: Update dbSchema2 with Business domain, verify NO tasks created
    LOG.info("Testing Business domain update on dbSchema2 - should NOT create task");
    String businessDomainPatchJson =
        String.format(
            """
        [
          {
            "op": "add",
            "path": "/domains",
            "value": [
              {
                "id": "%s",
                "type": "domain",
                "name": "%s",
                "fullyQualifiedName": "%s"
              }
            ]
          }
        ]
        """,
            businessDomain.getId(),
            businessDomain.getName(),
            businessDomain.getFullyQualifiedName());

    JsonNode businessDomainPatch = MAPPER.readTree(businessDomainPatchJson);
    client.databaseSchemas().patch(dbSchema2.getId(), businessDomainPatch);
    LOG.debug("Updated dbSchema2 with Business domain (not in include list)");

    // Wait and verify NO task is created for non-included domain
    await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              ListResponse<Task> tasks = listOpenApprovalTasks(client, schema2Fqn);
              assertTrue(tasks.getData().isEmpty(), "Should NOT have task for non-included domain");
            });
    LOG.debug("✓ Confirmed no task created for non-included domain");

    LOG.info("test_CheckChangeDescriptionTask completed successfully");

    // Cleanup
    try {
      client.workflowDefinitions().delete(workflow.getId().toString());
      client.databaseSchemas().delete(dbSchema1.getId().toString());
      client.databaseSchemas().delete(dbSchema2.getId().toString());
      client.databases().delete(database.getId().toString());
      client.databaseServices().delete(dbService.getId().toString());
      client.domains().delete(financeDomain.getId().toString());
      client.domains().delete(businessDomain.getId().toString());
      client.tags().delete(nonSensitiveTag.getId().toString());
      client.classifications().delete(testClassification.getId().toString());
      client.users().delete(owner1.getId().toString());
      client.users().delete(owner2.getId().toString());
      LOG.debug("✓ Cleaned up test entities");
    } catch (Exception e) {
      LOG.warn("Cleanup error: {}", e.getMessage());
    }
  }

  /**
   * Bug 2: a no-op change event must not invalidate a pending approval.
   *
   * <p>CE1 (admin) changes a gated field (tag) → approval task T1 is created and parked. CE2 is a
   * genuinely separate session: a DIFFERENT user (the schema owner) edits a non-gated trigger field
   * (description). It passes the entity-level trigger filter but fails checkChangeDescription, so it
   * creates no task. Using a different user is essential — OpenMetadata consolidates consecutive
   * same-user edits within the session window into a single change-set, which would fold the
   * pending gated tag into CE2 and make it (correctly) re-trigger approval. With a separate session,
   * CE2 is a true no-op: T1 must survive AND stay resolvable. Resolving it is the discriminator —
   * before the fix, the trigger-time terminate killed CE1's Flowable process, leaving T1 orphaned.
   */
  @Test
  void test_NoOpEventDoesNotInvalidatePendingApproval(TestNamespace ns) throws Exception {
    LOG.info("Starting test_NoOpEventDoesNotInvalidatePendingApproval");
    OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);
    String suffix = String.valueOf(System.currentTimeMillis());

    SupersedeFixtures fx = createTagApprovalFixtures(client, ns, suffix, "noop");
    try {
      String schemaFqn = fx.schema.getFullyQualifiedName();
      OpenMetadataClient ownerClient =
          SdkClients.createClient(fx.owner.getName(), fx.owner.getEmail(), new String[] {});

      patchAddTag(client, fx.schema.getId(), "PII.Sensitive");
      Task originalTask = awaitSingleOpenApprovalTask(client, schemaFqn);
      LOG.debug("CE1 created approval task {}", originalTask.getId());

      // CE2: a different user (the owner) edits the description — a trigger field, so it passes the
      // entity filter, but it is not gated, so the workflow creates no task. The different user
      // keeps it out of admin's session consolidation, so CE2 carries only the description change.
      patchEntityDescription(ownerClient, fx.schema.getId(), "no-op edit by owner " + suffix);

      await("no-op event must leave the original approval task untouched")
          .atMost(Duration.ofSeconds(45))
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                ListResponse<Task> open = listOpenApprovalTasks(client, schemaFqn);
                assertEquals(
                    1, open.getData().size(), "Exactly one approval task should remain open");
                assertEquals(
                    originalTask.getId(),
                    open.getData().getFirst().getId(),
                    "The original pending approval task must be the one still open");
              });

      ownerClient
          .tasks()
          .resolve(
              originalTask.getId().toString(),
              new ResolveTask().withResolutionType(TaskResolutionType.Approved));

      await("surviving task must resolve and drive the workflow to Approved")
          .atMost(Duration.ofSeconds(45))
          .pollInterval(Duration.ofSeconds(2))
          .until(() -> hasApprovalTaskWithStatus(client, schemaFqn, TaskEntityStatus.Approved));

      LOG.info("test_NoOpEventDoesNotInvalidatePendingApproval completed successfully");
    } finally {
      cleanupSupersedeFixtures(client, fx);
    }
  }

  /**
   * Bug 1: a new approval run supersedes the stale pending task.
   *
   * <p>CE1 creates and parks an approval task. CE3 makes another gated change, producing a new
   * approval run. When the new run materializes its task, the prior task must be Cancelled (no
   * orphaned OM task) and exactly one new open task must remain. The new task must be resolvable,
   * proving its Flowable process is live.
   */
  @Test
  void test_NewApprovalRunSupersedesStalePendingTask(TestNamespace ns) throws Exception {
    LOG.info("Starting test_NewApprovalRunSupersedesStalePendingTask");
    OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);
    String suffix = String.valueOf(System.currentTimeMillis());

    SupersedeFixtures fx = createTagApprovalFixtures(client, ns, suffix, "supersede");
    try {
      String schemaFqn = fx.schema.getFullyQualifiedName();

      patchAddTag(client, fx.schema.getId(), "PII.Sensitive");
      Task firstTask = awaitSingleOpenApprovalTask(client, schemaFqn);
      LOG.debug("CE1 created approval task {}", firstTask.getId());

      patchAddTag(client, fx.schema.getId(), "PII.None");

      await("new approval run must supersede the prior task")
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                ListResponse<Task> open = listOpenApprovalTasks(client, schemaFqn);
                assertEquals(1, open.getData().size(), "Exactly one approval task should be open");
                assertNotEquals(
                    firstTask.getId(),
                    open.getData().getFirst().getId(),
                    "A new approval task should have replaced the prior one");
                assertTrue(
                    hasApprovalTaskWithStatus(client, schemaFqn, TaskEntityStatus.Cancelled),
                    "The superseded approval task must be Cancelled, not orphaned");
              });

      Task supersedingTask = listOpenApprovalTasks(client, schemaFqn).getData().getFirst();
      OpenMetadataClient ownerClient =
          SdkClients.createClient(fx.owner.getName(), fx.owner.getEmail(), new String[] {});
      ownerClient
          .tasks()
          .resolve(
              supersedingTask.getId().toString(),
              new ResolveTask().withResolutionType(TaskResolutionType.Approved));

      await("superseding task must resolve and drive the workflow to Approved")
          .atMost(Duration.ofSeconds(45))
          .pollInterval(Duration.ofSeconds(2))
          .until(() -> hasApprovalTaskWithStatus(client, schemaFqn, TaskEntityStatus.Approved));

      LOG.info("test_NewApprovalRunSupersedesStalePendingTask completed successfully");
    } finally {
      cleanupSupersedeFixtures(client, fx);
    }
  }

  private static class SupersedeFixtures {
    final User owner;
    final DatabaseService dbService;
    final Database database;
    final DatabaseSchema schema;
    final WorkflowDefinition workflow;

    SupersedeFixtures(
        User owner,
        DatabaseService dbService,
        Database database,
        DatabaseSchema schema,
        WorkflowDefinition workflow) {
      this.owner = owner;
      this.dbService = dbService;
      this.database = database;
      this.schema = schema;
      this.workflow = workflow;
    }
  }

  private SupersedeFixtures createTagApprovalFixtures(
      OpenMetadataClient client, TestNamespace ns, String suffix, String label) throws Exception {
    User owner =
        client
            .users()
            .create(
                new CreateUser()
                    .withName(label + "_owner_" + suffix)
                    .withEmail(label + "_owner_" + suffix + "@example.com")
                    .withDisplayName("Supersede Owner"));

    DatabaseService dbService =
        client
            .databaseServices()
            .create(
                new CreateDatabaseService()
                    .withName(ns.prefix(label + "-db-service"))
                    .withServiceType(DatabaseServiceType.Mysql)
                    .withConnection(
                        new DatabaseConnection()
                            .withConfig(
                                new MysqlConnection()
                                    .withHostPort("localhost:3306")
                                    .withUsername("test")
                                    .withAuthType(new basicAuth().withPassword("test")))));

    Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix(label + "-database"))
                    .withService(dbService.getFullyQualifiedName()));

    DatabaseSchema schema =
        client
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix(label + "-schema"))
                    .withDatabase(database.getFullyQualifiedName())
                    .withOwners(List.of(owner.getEntityReference())));

    String workflowName = "SupersedeApprovalWorkflow_" + label + "_" + suffix;
    CreateWorkflowDefinition workflowRequest =
        MAPPER.readValue(
            tagApprovalWorkflowJson(workflowName, schema), CreateWorkflowDefinition.class);
    WorkflowDefinition workflow = client.workflowDefinitions().create(workflowRequest);
    trackWorkflow(workflowName, workflow.getId().toString());
    waitForWorkflowDeployment(client, workflowName);

    return new SupersedeFixtures(owner, dbService, database, schema, workflow);
  }

  /** The trigger admits only {@code schema}, so another test's schema edits start no run. */
  private String tagApprovalWorkflowJson(String workflowName, DatabaseSchema schema) {
    return """
        {
          "name": "%s",
          "displayName": "Supersede Approval Workflow",
          "description": "Creates an approval task only when gated tags change",
          "type": "eventBasedEntity",
          "trigger": {
            "type": "eventBasedEntity",
            "config": { "events": ["Updated"], "entityTypes": ["databaseSchema"], "filter": %s },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            { "name": "start", "type": "startEvent", "subType": "startEvent" },
            {
              "name": "checkChangeDesc",
              "type": "automatedTask",
              "subType": "checkChangeDescriptionTask",
              "displayName": "Check Gated Tags Changed",
              "config": { "condition": "OR", "rules": { "tags": ["PII.Sensitive", "PII.None"] } },
              "input": ["relatedEntity"],
              "inputNamespaceMap": { "relatedEntity": "global" },
              "branches": ["true", "false"]
            },
            {
              "name": "userApproval",
              "type": "userTask",
              "subType": "userApprovalTask",
              "displayName": "Approve Changes",
              "input": ["relatedEntity"],
              "output": ["updatedBy"],
              "branches": ["true", "false"],
              "config": {
                "assignees": { "addReviewers": true, "addOwners": true, "candidates": [] },
                "approvalThreshold": 1,
                "rejectionThreshold": 1
              },
              "inputNamespaceMap": { "relatedEntity": "global" }
            },
            {
              "name": "setApproved",
              "type": "automatedTask",
              "subType": "setEntityAttributeTask",
              "displayName": "Set Status to Approved",
              "config": { "fieldName": "status", "fieldValue": "Approved" },
              "input": ["relatedEntity", "updatedBy"],
              "inputNamespaceMap": { "relatedEntity": "global", "updatedBy": "userApproval" }
            },
            {
              "name": "setRejected",
              "type": "automatedTask",
              "subType": "setEntityAttributeTask",
              "displayName": "Set Status to Rejected",
              "config": { "fieldName": "status", "fieldValue": "Rejected" },
              "input": ["relatedEntity", "updatedBy"],
              "inputNamespaceMap": { "relatedEntity": "global", "updatedBy": "userApproval" }
            },
            {
              "name": "setDraft",
              "type": "automatedTask",
              "subType": "setEntityAttributeTask",
              "displayName": "Set Status to Draft",
              "config": { "fieldName": "status", "fieldValue": "Draft" },
              "input": ["relatedEntity", "updatedBy"],
              "inputNamespaceMap": { "relatedEntity": "global", "updatedBy": "global" }
            },
            { "name": "end", "type": "endEvent", "subType": "endEvent" }
          ],
          "edges": [
            { "from": "start", "to": "checkChangeDesc" },
            { "from": "checkChangeDesc", "to": "userApproval", "condition": "true" },
            { "from": "checkChangeDesc", "to": "setDraft", "condition": "false" },
            { "from": "userApproval", "to": "setApproved", "condition": "approve" },
            { "from": "userApproval", "to": "setRejected", "condition": "reject" },
            { "from": "setApproved", "to": "end" },
            { "from": "setRejected", "to": "end" },
            { "from": "setDraft", "to": "end" }
          ]
        }
        """
        .formatted(
            workflowName,
            ownEntitiesFilterJson(Entity.DATABASE_SCHEMA, schema.getFullyQualifiedName()));
  }

  private void patchAddTag(OpenMetadataClient client, UUID schemaId, String tagFqn)
      throws Exception {
    String patch =
        String.format(
            "[{\"op\":\"add\",\"path\":\"/tags\",\"value\":[{\"tagFQN\":\"%s\","
                + "\"source\":\"Classification\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}]}]",
            tagFqn);
    client.databaseSchemas().patch(schemaId, MAPPER.readTree(patch));
  }

  private Task awaitSingleOpenApprovalTask(OpenMetadataClient client, String schemaFqn) {
    await("approval task to be created for " + schemaFqn)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .until(() -> !listOpenApprovalTasks(client, schemaFqn).getData().isEmpty());
    try {
      return listOpenApprovalTasks(client, schemaFqn).getData().getFirst();
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  private boolean hasApprovalTaskWithStatus(
      OpenMetadataClient client, String schemaFqn, TaskEntityStatus status) {
    boolean found;
    try {
      Map<String, String> filters = new HashMap<>();
      filters.put("status", status.value());
      filters.put("category", TaskCategory.Approval.value());
      filters.put("aboutEntity", schemaFqn);
      found = !client.tasks().listWithFilters(filters).getData().isEmpty();
    } catch (Exception e) {
      found = false;
    }
    return found;
  }

  private void cleanupSupersedeFixtures(OpenMetadataClient client, SupersedeFixtures fx) {
    try {
      client.workflowDefinitions().delete(fx.workflow.getId().toString());
      client.databaseSchemas().delete(fx.schema.getId().toString());
      client.databases().delete(fx.database.getId().toString());
      client.databaseServices().delete(fx.dbService.getId().toString());
      client.users().delete(fx.owner.getId().toString());
    } catch (Exception e) {
      LOG.warn("Cleanup error: {}", e.getMessage());
    }
  }

  /**
   * A userApprovalTask node whose {@code config.transitionMetadata} is empty must still resolve.
   * Verifies the end-to-end contract: task creation projects the default approve/reject pair onto
   * {@code availableTransitions}, {@code POST /tasks/{id}/resolve} with {@code transitionId=approve}
   * succeeds, and Flowable routes the signal (task closes as Approved rather than staying Open).
   */
  @Test
  void test_UserApprovalTask_EmptyTransitionMetadata_TaskResolvesWithDefaultTransitions(
      TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);

    String workflowName = ns.prefix("emptyTransitionMeta").substring(0, 30);
    String dbServiceName = ns.prefix("emptyTransitionMetaSvc").substring(0, 30);

    String reviewerSuffix = UUID.randomUUID().toString().substring(0, 8);
    User reviewer =
        client
            .users()
            .create(
                new CreateUser()
                    .withName("empty_meta_rvwr_" + reviewerSuffix)
                    .withEmail("empty_meta_rvwr_" + reviewerSuffix + "@example.com")
                    .withDisplayName("Empty Meta Reviewer")
                    .withPassword("password123"));

    // userApprovalTask with NO transitionMetadata. branches ["true","false"] mirrors legacy BPMN
    // edge conditions (v200 migration rewrites those to approve/reject on redeploy).
    String workflowJson =
        """
            {
              "name": "%s",
              "displayName": "Empty Transition Metadata Workflow",
              "description": "userApprovalTask with no transitionMetadata — must still resolve",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {"entityTypes": ["table"], "events": ["Created"], "filter": %s},
                "output": ["relatedEntity", "updatedBy"]
              },
              "nodes": [
                {"name": "start", "type": "startEvent", "subType": "startEvent"},
                {
                  "name": "TaskReview",
                  "displayName": "Task Review",
                  "type": "userTask",
                  "subType": "userApprovalTask",
                  "config": {
                    "assignees": {
                      "addReviewers": false,
                      "addOwners": false,
                      "candidates": [
                        {"id": "%s", "type": "user",
                         "fullyQualifiedName": "%s", "name": "%s"}
                      ]
                    },
                    "approvalThreshold": 1,
                    "rejectionThreshold": 1,
                    "stageId": "review",
                    "stageDisplayName": "Review",
                    "taskStatus": "Open"
                  },
                  "input": ["relatedEntity"],
                  "inputNamespaceMap": {"relatedEntity": "global"},
                  "output": ["updatedBy"],
                  "branches": ["true", "false"]
                },
                {"name": "endApproved", "type": "endEvent", "subType": "endEvent"},
                {"name": "endRejected", "type": "endEvent", "subType": "endEvent"}
              ],
              "edges": [
                {"from": "start", "to": "TaskReview"},
                {"from": "TaskReview", "to": "endApproved", "condition": "approve"},
                {"from": "TaskReview", "to": "endRejected", "condition": "reject"}
              ],
              "config": {"storeStageStatus": false}
            }
            """
            .formatted(
                workflowName,
                ownEntitiesFilterJson(Entity.TABLE, dbServiceName + "."),
                reviewer.getId(),
                reviewer.getFullyQualifiedName(),
                reviewer.getName());

    CreateWorkflowDefinition workflow =
        JsonUtils.readValue(workflowJson, CreateWorkflowDefinition.class);
    client
        .getHttpClient()
        .executeForString(HttpMethod.POST, BASE_PATH, workflow, RequestOptions.builder().build());
    waitForWorkflowDeployment(client, workflowName);

    DatabaseService dbService =
        client.databaseServices().create(createDatabaseServiceRequest(dbServiceName));
    Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("db"))
                    .withService(dbService.getFullyQualifiedName()));
    DatabaseSchema schema =
        client
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("schema"))
                    .withDatabase(database.getFullyQualifiedName()));
    Table table =
        client
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("empty_meta_table"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));

    String tableFqn = table.getFullyQualifiedName();
    await()
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> !listOpenApprovalTasks(client, tableFqn).getData().isEmpty());

    Task task =
        listOpenApprovalTasks(client, tableFqn).getData().stream()
            .filter(
                t ->
                    t.getAssignees() != null
                        && t.getAssignees().stream()
                            .anyMatch(a -> reviewer.getName().equals(a.getName())))
            .findFirst()
            .orElseThrow(
                () -> new AssertionError("Task with expected reviewer assignee not found"));

    // Empty transitionMetadata on the userApprovalTask node triggers
    // resolveTransitionsForStage's default fallback at CreateTask time, so the task row must
    // carry the default approve/reject pair.
    assertEquals(
        2,
        task.getAvailableTransitions().size(),
        "userApprovalTask with empty transitionMetadata must project approve/reject");
    assertTrue(
        task.getAvailableTransitions().stream().anyMatch(t -> "approve".equals(t.getId())),
        "availableTransitions must contain default 'approve'");
    assertTrue(
        task.getAvailableTransitions().stream().anyMatch(t -> "reject".equals(t.getId())),
        "availableTransitions must contain default 'reject'");

    // /resolve on transitionId=approve returns 200 and Flowable routes the signal (redeployed
    // BPMN's approve/reject edge conditions match the projected id).
    OpenMetadataClient reviewerClient =
        SdkClients.createClient(reviewer.getName(), reviewer.getEmail(), new String[] {});
    ResolveTask resolveRequest =
        new ResolveTask()
            .withTransitionId("approve")
            .withResolutionType(TaskResolutionType.Approved);
    reviewerClient.tasks().resolve(task.getId().toString(), resolveRequest);

    await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .until(
            () -> {
              Task refetched = client.tasks().get(task.getId().toString());
              return refetched.getStatus() == TaskEntityStatus.Approved;
            });
  }

  @Test
  void test_ColumnCustomPropertyChange_TriggersWorkflow(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    // Tier.Tier1 is seeded and server-wide: read it, never create it.
    assertNotNull(SdkClients.adminClient().tags().getByName("Tier.Tier1"));
    assertWorkflowEventConsumerIsActive(client);
    String propName = ns.prefix("wfTriggerCp");
    String columnTypeName = "tableColumn";
    UUID workflowId = null;

    try {
      addColumnCustomProperty(client, columnTypeName, propName);

      CreateDatabaseService createService =
          createDatabaseServiceRequest(ns.prefix("colcp_wf_service"));
      DatabaseService service = client.databaseServices().create(createService);
      CreateDatabase createDatabase =
          new CreateDatabase().withName("colcp_wf_db").withService(service.getFullyQualifiedName());
      Database database = client.databases().create(createDatabase);
      CreateDatabaseSchema createSchema =
          new CreateDatabaseSchema()
              .withName("colcp_wf_schema")
              .withDatabase(database.getFullyQualifiedName());
      DatabaseSchema schema = client.databaseSchemas().create(createSchema);
      CreateTable createTable =
          new CreateTable()
              .withName("colcp_wf_table")
              .withDatabaseSchema(schema.getFullyQualifiedName())
              .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)));
      Table table = client.tables().create(createTable);

      // Scope the trigger to THIS table only. `columns` is a trigger field with an EMPTY include
      // (the default), so this workflow would otherwise fire on every table update in the cluster
      // and tag other concurrent tests' tables. The exclusion filter is TRUE for every table except
      // this one, so only this table can trigger it while it is deployed.
      String tableScopeFilter =
          MAPPER.writeValueAsString(
              MAPPER.writeValueAsString(
                  Map.of(
                      "!=",
                      List.of(
                          Map.of("var", "fullyQualifiedName"), table.getFullyQualifiedName()))));

      String workflowName = ns.prefix("colCpTrigger");
      String workflowJson =
          """
          {
            "name": "%s",
            "displayName": "Column CP Trigger",
            "description": "Fires when a table column custom property changes (empty include)",
            "trigger": {
              "type": "eventBasedEntity",
              "config": {
                "entityTypes": ["table"],
                "events": ["Updated"],
                "include": [],
                "exclude": [],
                "filter": {"table": %s}
              },
              "output": ["relatedEntity", "updatedBy"]
            },
            "nodes": [
              {"type": "startEvent", "subType": "startEvent", "name": "start", "displayName": "start"},
              {
                "type": "automatedTask",
                "subType": "setEntityAttributeTask",
                "name": "setTier",
                "displayName": "Set Tier",
                "config": {"fieldName": "tags", "fieldValue": "Tier.Tier1"},
                "input": ["relatedEntity", "updatedBy"],
                "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"},
                "output": []
              },
              {"type": "endEvent", "subType": "endEvent", "name": "end", "displayName": "end"}
            ],
            "edges": [
              {"from": "start", "to": "setTier"},
              {"from": "setTier", "to": "end"}
            ],
            "config": {"storeStageStatus": true}
          }
          """
              .formatted(workflowName, tableScopeFilter);

      CreateWorkflowDefinition workflowRequest =
          MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class);
      String createResponse =
          client
              .getHttpClient()
              .executeForString(
                  HttpMethod.POST, BASE_PATH, workflowRequest, RequestOptions.builder().build());
      workflowId = UUID.fromString(MAPPER.readTree(createResponse).get("id").asText());
      waitForWorkflowDeployment(client, workflowName);
      waitForEntityIndexedInSearch(client, "table_search_index", table.getFullyQualifiedName());

      // Setting a column custom property emits a table Updated event carrying
      // columns."id".extension. With an empty include, `columns` triggers by default (it is a
      // trigger field, not opt-in), so the workflow runs and sets Tier.Tier1 on the table.
      // Asserting the tier proves the column change fired the workflow. This is the regression
      // guard for the filter fix: before it, an empty-include workflow ignored column changes.
      String columnFQN = table.getFullyQualifiedName() + ".id";
      Map<String, Object> extension = new HashMap<>();
      extension.put(propName, "trigger-me");
      setColumnExtension(client, columnFQN, extension);

      await()
          .atMost(Duration.ofSeconds(180))
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                Table updated = client.tables().get(table.getId().toString(), "tags");
                boolean hasTier1 =
                    updated.getTags() != null
                        && updated.getTags().stream()
                            .anyMatch(tag -> "Tier.Tier1".equals(tag.getTagFQN()));
                assertTrue(
                    hasTier1,
                    "a column custom-property change must trigger the empty-include workflow");
              });
    } finally {
      if (workflowId != null) {
        try {
          client.workflowDefinitions().delete(workflowId);
        } catch (Exception ignored) {
          // best-effort cleanup so the empty-include workflow cannot affect other tests
        }
      }
      deleteColumnCustomProperty(client, columnTypeName, propName);
    }
  }

  private void addColumnCustomProperty(
      OpenMetadataClient client, String columnTypeName, String propName) throws Exception {
    Type columnType = getColumnType(client, columnTypeName);
    Type stringType =
        MAPPER.readValue(
            client
                .getHttpClient()
                .executeForString(HttpMethod.GET, "/v1/metadata/types/name/string", null),
            Type.class);
    CustomProperty customProperty =
        new CustomProperty()
            .withName(propName)
            .withDescription("Workflow trigger test property: " + propName)
            .withPropertyType(stringType.getEntityReference());
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/metadata/types/" + columnType.getId().toString(),
            customProperty,
            Type.class);
  }

  private Type getColumnType(OpenMetadataClient client, String columnTypeName) throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/metadata/types/name/" + columnTypeName + "?fields=customProperties",
                null);
    return MAPPER.readValue(response, Type.class);
  }

  private void setColumnExtension(
      OpenMetadataClient client, String columnFQN, Map<String, Object> extension) throws Exception {
    UpdateColumn updateColumn = new UpdateColumn();
    updateColumn.setExtension(extension);
    String encodedFqn = URLEncoder.encode(columnFQN, StandardCharsets.UTF_8).replace("+", "%20");
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT, "/v1/columns/name/" + encodedFqn + "?entityType=table", updateColumn);
  }

  private void deleteColumnCustomProperty(
      OpenMetadataClient client, String columnTypeName, String propName) {
    try {
      Type columnType = getColumnType(client, columnTypeName);
      client
          .getHttpClient()
          .execute(
              HttpMethod.DELETE,
              "/v1/metadata/types/" + columnType.getId().toString() + "/" + propName,
              null,
              Void.class);
    } catch (Exception e) {
      LOG.warn("Failed to clean up column custom property {}: {}", propName, e.getMessage());
    }
  }

  /** Approves an owner gate, then a second owner gate that the first approval's stage write fed. */
  private static final String TWO_OWNER_GATES_WORKFLOW =
      """
      {
        "name": "%s",
        "description": "Two consecutive owner approvals",
        "trigger": {
          "type": "eventBasedEntity",
          "config": {
            "entityTypes": ["domain"],
            "events": ["Updated"],
            "exclude": ["entityStatus"],
            "filter": {"domain": %s}
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "type": "startEvent", "subType": "startEvent"},
          {"name": "ApproveFirst", "type": "userTask", "subType": "userApprovalTask",
           "config": {"assignees": {"addOwners": true, "emptyAssigneeStrategy": "wait"},
                      "approvalThreshold": 1, "rejectionThreshold": 1},
           "inputNamespaceMap": {"relatedEntity": "global"}, "output": ["updatedBy"]},
          {"name": "SetInReview", "type": "automatedTask", "subType": "setEntityAttributeTask",
           "config": {"fieldName": "entityStatus", "fieldValue": "In Review"},
           "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "ApproveFirst"}},
          {"name": "ApproveSecond", "type": "userTask", "subType": "userApprovalTask",
           "config": {"assignees": {"addOwners": true, "emptyAssigneeStrategy": "wait"},
                      "approvalThreshold": 1, "rejectionThreshold": 1},
           "inputNamespaceMap": {"relatedEntity": "global"}, "output": ["updatedBy"]},
          {"name": "SetApproved", "type": "automatedTask", "subType": "setEntityAttributeTask",
           "config": {"fieldName": "entityStatus", "fieldValue": "Approved"},
           "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "ApproveSecond"}},
          {"name": "end", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [
          {"from": "start", "to": "ApproveFirst"},
          {"from": "ApproveFirst", "to": "SetInReview", "condition": "approve"},
          {"from": "ApproveFirst", "to": "end", "condition": "reject"},
          {"from": "SetInReview", "to": "ApproveSecond"},
          {"from": "ApproveSecond", "to": "SetApproved", "condition": "approve"},
          {"from": "ApproveSecond", "to": "end", "condition": "reject"},
          {"from": "SetApproved", "to": "end"}
        ],
        "config": {"storeStageStatus": false}
      }""";

  @Test
  void test_sameOwnerApprovesConsecutiveGates(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = user1().client();
    EntityReference owner = user1().ref();
    Domain domain = createOwnedDomain(admin, ns, owner);
    deployTwoOwnerGates(admin, ns, domain);
    patchDomainDescription(admin, domain, "Ready for review");

    Task first = awaitOpenApprovalTask(ownerClient, domain.getFullyQualifiedName(), null);
    approveAs(ownerClient, first);
    Task second = awaitOpenApprovalTask(ownerClient, domain.getFullyQualifiedName(), first.getId());
    assertEquals(Set.of(owner.getId()), assigneeIds(second));

    approveAs(ownerClient, second);
    awaitDomainStatus(admin, domain, EntityStatus.APPROVED);
  }

  private static Domain createOwnedDomain(
      OpenMetadataClient admin, TestNamespace ns, EntityReference owner) {
    return admin
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.shortPrefix("ownerGates"))
                .withDescription("Domain approved by its owner at two gates")
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withOwners(List.of(owner)));
  }

  private void deployTwoOwnerGates(OpenMetadataClient admin, TestNamespace ns, Domain domain)
      throws Exception {
    // The trigger filter excludes what it matches, so only this domain starts the workflow.
    String onlyThisDomain =
        MAPPER.writeValueAsString(
            MAPPER.writeValueAsString(
                Map.of(
                    "!=",
                    List.of(Map.of("var", "fullyQualifiedName"), domain.getFullyQualifiedName()))));
    String workflowName = "ownerGatesFlow_" + ns.shortPrefix();
    WorkflowDefinition created =
        admin
            .workflowDefinitions()
            .create(
                MAPPER.readValue(
                    TWO_OWNER_GATES_WORKFLOW.formatted(workflowName, onlyThisDomain),
                    CreateWorkflowDefinition.class));
    trackWorkflow(created.getName(), created.getId().toString());
    waitForWorkflowDeployment(admin, workflowName);
  }

  private static void patchDomainDescription(OpenMetadataClient admin, Domain domain, String text)
      throws Exception {
    admin
        .domains()
        .patch(
            domain.getId(),
            MAPPER.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"%s\"}]"
                    .formatted(text)));
  }

  private static void awaitDomainStatus(
      OpenMetadataClient admin, Domain domain, EntityStatus status) {
    await("domain %s to reach %s".formatted(domain.getName(), status))
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertEquals(
                    status, admin.domains().get(domain.getId().toString()).getEntityStatus()));
  }

  /** A lifecycle playbook whose only gate never opens, so whatever it enrols stays put. */
  private static final String HOLDING_PLAYBOOK =
      """
      {
        "name": "%1$s",
        "description": "Lifecycle playbook that holds its assets in the first stage",
        "trigger": {
          "type": "eventBasedEntity",
          "config": {
            "entityTypes": ["%2$s"],
            "events": ["Created", "Updated"],
            "exclude": ["entityStatus"],
            "filter": {"%2$s": %3$s}
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "type": "startEvent", "subType": "startEvent"},
          {"name": "Gate", "type": "automatedTask", "subType": "checkEntityAttributesTask",
           "config": {"rules": "{\\"==\\":[{\\"var\\":\\"name\\"},\\"never\\"]}"},
           "inputNamespaceMap": {"relatedEntity": "global"}},
          {"name": "SetInReview", "type": "automatedTask", "subType": "setEntityAttributeTask",
           "config": {"fieldName": "entityStatus", "fieldValue": "In Review"},
           "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"}},
          {"name": "end", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [
          {"from": "start", "to": "Gate"},
          {"from": "Gate", "to": "SetInReview", "condition": "true"},
          {"from": "Gate", "to": "end", "condition": "false"},
          {"from": "SetInReview", "to": "end"}
        ],
        "config": {
          "storeStageStatus": true,
          "lifecycle": {"version": 1, "entityType": "%2$s", "gates": []}
        }
      }""";

  /** Approves through the owners and leaves the stage to the approval itself. */
  private static final String APPROVAL_ONLY_WORKFLOW =
      """
      {
        "name": "%s",
        "description": "Single owner approval with no stage writes of its own",
        "trigger": {
          "type": "eventBasedEntity",
          "config": {
            "entityTypes": ["domain"],
            "events": ["Updated"],
            "exclude": ["entityStatus"],
            "filter": {"domain": %s}
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "type": "startEvent", "subType": "startEvent"},
          {"name": "Approve", "type": "userTask", "subType": "userApprovalTask",
           "config": {"assignees": {"addOwners": true, "emptyAssigneeStrategy": "wait"},
                      "approvalThreshold": 1, "rejectionThreshold": 1},
           "inputNamespaceMap": {"relatedEntity": "global"}, "output": ["updatedBy"]},
          {"name": "end", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [
          {"from": "start", "to": "Approve"},
          {"from": "Approve", "to": "end", "condition": "approve"},
          {"from": "Approve", "to": "end", "condition": "reject"}
        ],
        "config": {"storeStageStatus": false}
      }""";

  @Test
  void test_lifecyclePlaybookEnrolsAssetsWithoutReviewersInDraft(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Glossary glossary =
        admin
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("playbookGlossary"))
                    .withDescription("Glossary without reviewers"));
    String termName = ns.shortPrefix("playbookTerm");
    String metricName = ns.shortPrefix("playbookMetric");
    // Names sort before the default approval workflows, so these playbooks own the stage.
    deployHoldingPlaybook(
        admin, "AGlossaryLifecycle_" + ns.shortPrefix(), "glossaryTerm", termName);
    deployHoldingPlaybook(admin, "AMetricLifecycle_" + ns.shortPrefix(), "metric", metricName);

    GlossaryTerm term =
        admin
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName(termName)
                    .withDescription("Term the playbook enrols")
                    .withGlossary(glossary.getFullyQualifiedName()));
    Metric metric =
        admin
            .metrics()
            .create(
                new CreateMetric()
                    .withName(metricName)
                    .withDescription("Metric the playbook enrols")
                    .withMetricType(MetricType.COUNT)
                    .withUnitOfMeasurement(MetricUnitOfMeasurement.SIZE));
    GlossaryTerm outsideThePlaybook =
        admin
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName(ns.shortPrefix("otherTerm"))
                    .withDescription("Term no playbook applies to")
                    .withGlossary(glossary.getFullyQualifiedName()));

    assertEquals(EntityStatus.DRAFT, term.getEntityStatus());
    assertEquals(EntityStatus.DRAFT, metric.getEntityStatus());
    assertEquals(EntityStatus.APPROVED, outsideThePlaybook.getEntityStatus());
  }

  /**
   * An approval workflow acts on the entity once its approver approves: one row per entity type.
   * Row "domain": a single owner approval with no stage writes of its own approves the domain. The
   * other rows: the reviewer's approval runs the workflow's description write, on creation and
   * again on a later edit.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"domain", "dataContract", "tag", "dataProduct", "metric", "testCase"})
  void test_approvalOnlyWorkflowApprovesTheEntity(String entityType, TestNamespace ns)
      throws Exception {
    if ("domain".equals(entityType)) {
      approvalOnlyWorkflowApprovesADomain(ns);
    } else {
      approvalPublishesTheWorkflowsWrite(entityType, ns);
    }
  }

  private void approvalOnlyWorkflowApprovesADomain(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = user1().client();
    EntityReference owner = user1().ref();
    // Domains have no default stage workflow, so this workflow's task is the only one opened.
    Domain domain =
        admin
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.shortPrefix("approvalOnly"))
                    .withDescription("Domain approved by its owner")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withOwners(List.of(owner)));
    String onlyThisDomain =
        MAPPER.writeValueAsString(
            MAPPER.writeValueAsString(
                Map.of(
                    "!=",
                    List.of(Map.of("var", "fullyQualifiedName"), domain.getFullyQualifiedName()))));
    String workflowName = "approvalOnlyFlow_" + ns.shortPrefix();
    WorkflowDefinition created =
        admin
            .workflowDefinitions()
            .create(
                MAPPER.readValue(
                    APPROVAL_ONLY_WORKFLOW.formatted(workflowName, onlyThisDomain),
                    CreateWorkflowDefinition.class));
    trackWorkflow(created.getName(), created.getId().toString());
    waitForWorkflowDeployment(admin, workflowName);

    admin
        .domains()
        .patch(
            domain.getId(),
            MAPPER.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"Ready for review\"}]"));
    Task approval =
        awaitOpenApprovalTaskOf(ownerClient, domain.getFullyQualifiedName(), created.getId());
    ownerClient
        .tasks()
        .resolve(
            approval.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));

    await("the approval to approve the domain")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertEquals(
                    EntityStatus.APPROVED,
                    admin.domains().get(domain.getId().toString()).getEntityStatus()));
  }

  /**
   * A lifecycle playbook whose owners approve moving the asset to In Review then Approved, and that
   * offers Deprecated on request with the owners approving: name, entity filter and entity type.
   */
  private static final String DEPRECATE_ON_REQUEST_PLAYBOOK =
      """
      {
        "name": "%1$s",
        "description": "Lifecycle playbook with an onboarding approval and on-request transitions",
        "trigger": {
          "type": "eventBasedEntity",
          "config": {
            "entityTypes": ["%3$s"],
            "events": ["Created", "Updated"],
            "exclude": ["entityStatus"],
            "filter": {"%3$s": %2$s}
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "type": "startEvent", "subType": "startEvent"},
          {"name": "Onboard", "type": "userTask", "subType": "userApprovalTask",
           "config": {"assignees": {"addOwners": true, "emptyAssigneeStrategy": "wait"},
                      "approvalThreshold": 1, "rejectionThreshold": 1,
                      "lifecycleMove": {"stage": "Draft", "targetStage": "Approved"}},
           "inputNamespaceMap": {"relatedEntity": "global"}, "output": ["updatedBy"]},
          {"name": "SetApproved", "type": "automatedTask", "subType": "setEntityAttributeTask",
           "config": {"fieldName": "status", "fieldValue": "Approved"},
           "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "Onboard"}},
          {"name": "end", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [
          {"from": "start", "to": "Onboard"},
          {"from": "Onboard", "to": "SetApproved", "condition": "approve"},
          {"from": "Onboard", "to": "end", "condition": "reject"},
          {"from": "SetApproved", "to": "end"}
        ],
        "config": {
          "storeStageStatus": true,
          "lifecycle": {"version": 1, "entityType": "%3$s", "gates": [], "transitions": %4$s}
        }
      }""";

  private static final String DEFAULT_TRANSITIONS =
      """
      [{"to": "Deprecated", "trigger": "onRequest", "approval": {"assignees": ["owners"]}},
       {"from": ["Approved"], "to": "In Review", "trigger": "onRequest",
        "approval": {"assignees": ["owners"]}}]""";

  // Moves a Draft asset to In Review on every run; requests move it to Rejected and back to Draft.
  private static final String DRAFT_TO_REVIEW_PLAYBOOK =
      """
      {
        "name": "%1$s",
        "description": "Lifecycle playbook that moves Draft assets to In Review",
        "trigger": {
          "type": "eventBasedEntity",
          "config": {
            "entityTypes": ["%3$s"],
            "events": ["Created", "Updated"],
            "exclude": ["entityStatus"],
            "filter": {"%3$s": %2$s}
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "type": "startEvent", "subType": "startEvent"},
          {"name": "InDraft", "type": "automatedTask", "subType": "checkEntityAttributesTask",
           "config": {"rules": "{\\"==\\":[{\\"var\\":\\"entityStatus\\"},\\"Draft\\"]}"},
           "inputNamespaceMap": {"relatedEntity": "global"}},
          {"name": "SetInReview", "type": "automatedTask", "subType": "setEntityAttributeTask",
           "config": {"fieldName": "status", "fieldValue": "In Review"},
           "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"}},
          {"name": "end", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [
          {"from": "start", "to": "InDraft"},
          {"from": "InDraft", "to": "SetInReview", "condition": "true"},
          {"from": "InDraft", "to": "end", "condition": "false"},
          {"from": "SetInReview", "to": "end"}
        ],
        "config": {
          "storeStageStatus": true,
          "lifecycle": {"version": 1, "entityType": "%3$s", "gates": [], "transitions": %4$s}
        }
      }""";

  @Test
  void test_approvedStatusRequestMovesTheAssetAndEndsItsOnboardingApproval(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = user1().client();
    WorkflowDefinition playbook = deployDeprecateOnRequestPlaybook(admin, ns, "deprecateApproved");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("deprecateApproved"));
    Task onboarding =
        awaitOpenApprovalTaskOf(ownerClient, domain.getFullyQualifiedName(), playbook.getId());

    Task request = requestStatus(admin, domain, "Deprecated", "Replaced by a newer domain");
    assertEquals(
        List.of(user1().name()),
        request.getAssignees().stream().map(EntityReference::getName).toList());
    ownerClient
        .tasks()
        .resolve(
            request.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));

    await("the approved request to deprecate the domain and end its onboarding approval")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              assertEquals(
                  EntityStatus.DEPRECATED,
                  admin.domains().get(domain.getId().toString()).getEntityStatus());
              assertNotEquals(
                  TaskEntityStatus.Open,
                  admin.tasks().get(onboarding.getId().toString()).getStatus());
            });
    assertEquals(List.of(), requestableStages(admin, Entity.DOMAIN, domain.getId()));
  }

  @Test
  void test_rejectedStatusRequestLeavesTheStageAndTheOnboardingApproval(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = user1().client();
    WorkflowDefinition playbook = deployDeprecateOnRequestPlaybook(admin, ns, "deprecateRejected");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("deprecateRejected"));
    Task onboarding =
        awaitOpenApprovalTaskOf(ownerClient, domain.getFullyQualifiedName(), playbook.getId());
    EntityStatus before = admin.domains().get(domain.getId().toString()).getEntityStatus();

    Task request = requestStatus(admin, domain, "Deprecated", "No longer used");
    ownerClient
        .tasks()
        .resolve(
            request.getId().toString(),
            new ResolveTask()
                .withResolutionType(TaskResolutionType.Rejected)
                .withComment("Still in use"));

    await("the rejected request to close")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertNotEquals(
                    TaskEntityStatus.Open,
                    admin.tasks().get(request.getId().toString()).getStatus()));
    assertEquals(before, admin.domains().get(domain.getId().toString()).getEntityStatus());
    assertEquals(
        TaskEntityStatus.Open, admin.tasks().get(onboarding.getId().toString()).getStatus());
  }

  @Test
  void test_statusRequestForAStageTheLifecycleDoesNotOfferIsRejected(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    deployDeprecateOnRequestPlaybook(admin, ns, "archiveUnoffered");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("archiveUnoffered"));

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () -> requestStatus(admin, domain, "Archived", "Archive it"));
    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("does not offer Archived on request"));
  }

  @Test
  void test_secondStatusRequestWhileOneIsOpenIsRejected(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    deployDeprecateOnRequestPlaybook(admin, ns, "requestTwice");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("requestTwice"));
    requestStatus(admin, domain, "Deprecated", "First request");

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () -> requestStatus(admin, domain, "Deprecated", "Second request"));
    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("already has an open status request"));
  }

  @Test
  void test_requestableStagesFollowTheLifecycleThatOwnsTheEntity(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    deployDeprecateOnRequestPlaybook(admin, ns, "requestOffered");
    Domain offered = domainOwnedByUser1(admin, ns.shortPrefix("requestOffered"));
    Domain notOffered = domainOwnedByUser1(admin, ns.shortPrefix("requestNotOffered"));

    assertEquals(List.of("Deprecated"), requestableStages(admin, Entity.DOMAIN, offered.getId()));
    assertEquals(List.of(), requestableStages(admin, Entity.DOMAIN, notOffered.getId()));
    OpenMetadataException missing =
        assertThrows(
            OpenMetadataException.class,
            () -> requestableStages(admin, Entity.DOMAIN, UUID.randomUUID()));
    assertEquals(404, missing.getStatusCode());
  }

  @Test
  void test_withdrawnStatusRequestCanBeRaisedAgain(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    deployDeprecateOnRequestPlaybook(admin, ns, "requestWithdrawn");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("requestWithdrawn"));
    Task request = requestStatus(admin, domain, "Deprecated", "Raised by mistake");

    admin.tasks().close(request.getId().toString(), "Withdrawn");

    assertNotEquals(
        TaskEntityStatus.Open, admin.tasks().get(request.getId().toString()).getStatus());
    Task again = requestStatus(admin, domain, "Deprecated", "Raised again");
    assertEquals(TaskEntityStatus.Open, again.getStatus());
  }

  @Test
  void test_statusRequestIsDecidedAsRequested(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = user1().client();
    deployDeprecateOnRequestPlaybook(admin, ns, "decidedAsRequested");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("decidedAsRequested"));
    Task request = requestStatus(admin, domain, "Deprecated", "No longer used");

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                ownerClient
                    .tasks()
                    .resolve(
                        request.getId().toString(),
                        new ResolveTask()
                            .withResolutionType(TaskResolutionType.Approved)
                            .withPayload(
                                new Payload().withAdditionalProperty("newStatus", "Archived"))));
    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("decided as requested"));
    assertEquals(TaskEntityStatus.Open, admin.tasks().get(request.getId().toString()).getStatus());
  }

  @Test
  void test_statusRequestRaisedByTheOnlyOwnerGoesToTheAdmins(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    deployDeprecateOnRequestPlaybook(admin, ns, "requestedByOwner");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("requestedByOwner"));

    Task request = requestStatus(user1().client(), domain, "Deprecated", "Moved to another domain");

    List<String> approvers = request.getAssignees().stream().map(EntityReference::getName).toList();
    assertFalse(approvers.contains(user1().name()));
    assertTrue(approvers.contains("admin"));
  }

  @Test
  void test_aTransitionIsOfferedOnlyFromItsStagesAndMovesTheAssetBackOntoThePath(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = user1().client();
    WorkflowDefinition playbook = deployDeprecateOnRequestPlaybook(admin, ns, "reopened");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("reopened"));
    Task onboarding =
        awaitOpenApprovalTaskOf(ownerClient, domain.getFullyQualifiedName(), playbook.getId());

    assertEquals(List.of("Deprecated"), requestableStages(admin, Entity.DOMAIN, domain.getId()));
    OpenMetadataException notYet =
        assertThrows(
            OpenMetadataException.class,
            () -> requestStatus(admin, domain, "In Review", "Reopen it"));
    assertEquals(400, notYet.getStatusCode());

    ownerClient
        .tasks()
        .resolve(
            onboarding.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));
    await("the onboarding approval to approve the domain")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () ->
                admin.domains().get(domain.getId().toString()).getEntityStatus()
                    == EntityStatus.APPROVED);
    assertEquals(
        List.of("Deprecated", "In Review"),
        requestableStages(admin, Entity.DOMAIN, domain.getId()));

    Task reopen = requestStatus(admin, domain, "In Review", "Definitions changed, review again");
    ownerClient
        .tasks()
        .resolve(
            reopen.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));

    await("the approved request to move the domain back to In Review")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () ->
                admin.domains().get(domain.getId().toString()).getEntityStatus()
                    == EntityStatus.IN_REVIEW);
    assertEquals(List.of("Deprecated"), requestableStages(admin, Entity.DOMAIN, domain.getId()));
  }

  @Test
  void test_aStatusRequestIsOfferedAndAcceptedOnlyWhileItsConditionsHold(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    deployPlaybook(
        admin,
        ns,
        "retireWhenNoted",
        DEPRECATE_ON_REQUEST_PLAYBOOK,
        """
        [{"to": "Archived", "trigger": "onRequest", "approval": {"assignees": ["owners"]},
          "conditions": "{\\"in\\":[\\"retire\\",{\\"var\\":\\"description\\"}]}"}]""");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("retireWhenNoted"));

    assertEquals(List.of(), requestableStages(admin, Entity.DOMAIN, domain.getId()));
    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () -> requestStatus(admin, domain, "Archived", "Archive it"));
    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("does not meet the conditions"));

    Domain noted = admin.domains().get(domain.getId().toString());
    noted.setDescription("Scheduled to retire next quarter");
    admin.domains().update(noted.getId().toString(), noted);

    assertEquals(List.of("Archived"), requestableStages(admin, Entity.DOMAIN, domain.getId()));
    assertEquals(
        TaskEntityStatus.Open, requestStatus(admin, domain, "Archived", "Retiring").getStatus());
  }

  @Test
  void test_anApprovedRequestMovesTheAssetAndTheLifecycleCarriesOnAtOnce(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = user1().client();
    deployPlaybook(
        admin,
        ns,
        "reworked",
        DRAFT_TO_REVIEW_PLAYBOOK,
        """
        [{"to": "Rejected", "trigger": "onRequest", "approval": {"assignees": ["owners"]}},
         {"from": ["Rejected"], "to": "Draft", "trigger": "onRequest",
          "approval": {"assignees": ["owners"]}}]""");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("reworked"));
    approveRequest(ownerClient, requestStatus(admin, domain, "Rejected", "Not ready"));
    awaitStage(admin, domain, EntityStatus.REJECTED);

    approveRequest(ownerClient, requestStatus(admin, domain, "Draft", "Rework it"));

    // The approved move lands on Draft, and the lifecycle runs again from there without any edit:
    // its Draft step moves the domain on to In Review.
    awaitStage(admin, domain, EntityStatus.IN_REVIEW);
  }

  @Test
  void test_aStatusRequestIsRefusedOnceTheAssetHasMovedSinceItWasRaised(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = user1().client();
    WorkflowDefinition playbook = deployDeprecateOnRequestPlaybook(admin, ns, "movedSince");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("movedSince"));
    Task onboarding =
        awaitOpenApprovalTaskOf(ownerClient, domain.getFullyQualifiedName(), playbook.getId());
    Task request = requestStatus(admin, domain, "Deprecated", "Raised before approval");

    approveRequest(ownerClient, onboarding);
    awaitStage(admin, domain, EntityStatus.APPROVED);

    // The request was raised from the earlier stage, so its approvers are that transition's; the
    // asset has moved since, so a new request has to go to the approvers of the stage it is in now.
    OpenMetadataException refused =
        assertThrows(OpenMetadataException.class, () -> approveRequest(ownerClient, request));
    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("has moved"));
    assertEquals(
        EntityStatus.APPROVED, admin.domains().get(domain.getId().toString()).getEntityStatus());
  }

  @Test
  void test_aStatusRequestIsDecidedOnlyByTheApproversItsTransitionNames(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    EntityReference approver = user2().ref();
    deployPlaybook(
        admin,
        ns,
        "namedApprover",
        DEPRECATE_ON_REQUEST_PLAYBOOK,
        """
        [{"to": "Deprecated", "trigger": "onRequest",
          "approval": {"assignees": [], "candidates": [{"id": "%s", "type": "user"}]}}]"""
            .formatted(approver.getId()));
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("namedApprover"));
    Task request = requestStatus(admin, domain, "Deprecated", "Replaced by a new domain");

    // The owner may edit the domain but is not one of the transition's approvers.
    OpenMetadataException notAssigned =
        assertThrows(OpenMetadataException.class, () -> approveRequest(user1().client(), request));
    assertEquals(403, notAssigned.getStatusCode());

    // Nor can the owner make themselves an approver: only an admin reassigns a status request.
    EntityReference owner = user1().ref();
    OpenMetadataException notReassignable =
        assertThrows(
            OpenMetadataException.class,
            () ->
                user1()
                    .client()
                    .tasks()
                    .patch(
                        request.getId(),
                        MAPPER.readTree(
                            """
                            [{"op": "add", "path": "/assignees/-",
                              "value": {"id": "%s", "type": "user"}}]"""
                                .formatted(owner.getId()))));
    assertEquals(400, notReassignable.getStatusCode());
    assertTrue(notReassignable.getMessage().contains("Only an admin can reassign"));
    BulkTaskOperationResult bulkAssign =
        user1()
            .client()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/tasks/bulk",
                new BulkTaskOperation()
                    .withTaskIds(List.of(request.getId().toString()))
                    .withOperation(BulkTaskOperationType.Assign)
                    .withParams(
                        new BulkTaskOperationParams()
                            .withAssignees(List.of(owner.getFullyQualifiedName()))),
                BulkTaskOperationResult.class);
    assertEquals(0, bulkAssign.getSuccessful());
    assertEquals(1, bulkAssign.getFailed());
    assertEquals(
        List.of(approver.getId()),
        admin.tasks().get(request.getId().toString(), "assignees").getAssignees().stream()
            .map(EntityReference::getId)
            .toList());

    // The named approver decides it without being able to edit the domain.
    approveRequest(user2().client(), request);
    awaitStage(admin, domain, EntityStatus.DEPRECATED);
  }

  @Test
  void test_aRaisedStatusRequestCannotBeEdited(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    deployDeprecateOnRequestPlaybook(admin, ns, "editedRequest");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("editedRequest"));
    Task request = requestStatus(admin, domain, "Deprecated", "No longer used");

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                admin
                    .tasks()
                    .patch(
                        request.getId(),
                        MAPPER.readTree(
                            """
                            [{"op": "replace", "path": "/payload/newStatus",
                              "value": "Archived"}]""")));
    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("cannot be edited once raised"));
    assertEquals(
        "Deprecated",
        JsonUtils.getMap(admin.tasks().get(request.getId().toString()).getPayload())
            .get("newStatus"));
  }

  @Test
  void test_aWithdrawnStatusRequestEndsItsRunAsCancelled(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    deployDeprecateOnRequestPlaybook(admin, ns, "withdrawnRun");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("withdrawnRun"));
    Task request = requestStatus(admin, domain, "Deprecated", "Raised by mistake");
    Task bound =
        await("the status request to join its workflow run")
            .atMost(Duration.ofSeconds(60))
            .pollInterval(Duration.ofSeconds(1))
            .until(
                () -> admin.tasks().get(request.getId().toString()),
                task -> task.getWorkflowInstanceId() != null);
    String workflowName =
        admin.workflowDefinitions().get(bound.getWorkflowDefinitionId().toString()).getName();
    String runId = bound.getWorkflowInstanceId().toString();

    admin.tasks().close(request.getId().toString(), "Withdrawn");

    // A withdrawal is a user's close: the run is cancelled, and nothing later records it as failed.
    await("the withdrawn request's run to stay CANCELLED")
        .during(Duration.ofSeconds(5))
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () ->
                WorkflowInstance.WorkflowStatus.CANCELLED
                    .value()
                    .equals(workflowInstanceStatus(admin, workflowName, runId)));
  }

  @Test
  void test_statusRequestsRaisedTogetherThroughPutLeaveOneOpen(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    deployDeprecateOnRequestPlaybook(admin, ns, "putTwice");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("putTwice"));
    String body =
        MAPPER.writeValueAsString(
            new CreateTask()
                .withCategory(TaskCategory.MetadataUpdate)
                .withType(TaskEntityType.StatusUpdate)
                .withAbout("<#E::domain::" + domain.getFullyQualifiedName() + ">")
                .withDescription("Raised twice at once")
                .withPayload(Map.of("newStatus", "Deprecated", "reason", "Raised twice")));
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Future<Boolean>> raised =
          pool.invokeAll(
              List.of(() -> putStatusRequest(admin, body), () -> putStatusRequest(admin, body)));
      long created = 0;
      for (Future<Boolean> attempt : raised) {
        created += attempt.get() ? 1 : 0;
      }
      assertEquals(1, created, "exactly one of two requests raised at once is created");
    } finally {
      pool.shutdownNow();
    }
    assertEquals(1, openStatusRequests(admin, domain).size());
  }

  @Test
  void test_anApprovedRequestEndsTheOnboardingRunOfALifecycleChosenByAnUnloadedField(
      TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = user1().client();
    // The lifecycle owns only domains that report childrenCount, a field the status write does not
    // load: the run it ends has to be found from a full read of the domain.
    String domainName = ns.shortPrefix("unloadedField");
    String filter =
        MAPPER.writeValueAsString(
            MAPPER.writeValueAsString(
                Map.of(
                    "or",
                    List.of(
                        Map.of("!=", List.of(Map.of("var", "name"), domainName)),
                        Map.of("==", Arrays.asList(Map.of("var", "childrenCount"), null))))));
    String workflowName = "ALifecycle_" + ns.shortPrefix();
    WorkflowDefinition playbook =
        admin
            .workflowDefinitions()
            .create(
                MAPPER.readValue(
                    DEPRECATE_ON_REQUEST_PLAYBOOK.formatted(
                        workflowName, filter, Entity.DOMAIN, DEFAULT_TRANSITIONS),
                    CreateWorkflowDefinition.class));
    trackWorkflow(playbook.getName(), playbook.getId().toString());
    waitForWorkflowDeployment(admin, workflowName);
    Domain domain = domainOwnedByUser1(admin, domainName);
    Task onboarding =
        awaitOpenApprovalTaskOf(ownerClient, domain.getFullyQualifiedName(), playbook.getId());

    approveRequest(ownerClient, requestStatus(admin, domain, "Deprecated", "Replaced"));

    awaitStage(admin, domain, EntityStatus.DEPRECATED);
    await("the onboarding approval to end with the move")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () ->
                admin.tasks().get(onboarding.getId().toString()).getStatus()
                    != TaskEntityStatus.Open);
  }

  @Test
  void test_aStatusRequestIsRejectedWithTheCommentItsRejectFormAsksFor(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    deployDeprecateOnRequestPlaybook(admin, ns, "rejectWithComment");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("rejectWithComment"));
    Task request = requestStatus(admin, domain, "Deprecated", "Replaced by a new domain");
    // The task panel sends the request's fields back with the reject form's comment.
    Payload rejectForm =
        MAPPER
            .convertValue(request.getPayload(), Payload.class)
            .withAdditionalProperty("comment", "Keep it until the new domain is live");

    user1()
        .client()
        .tasks()
        .resolve(
            request.getId().toString(),
            new ResolveTask()
                .withTransitionId("reject")
                .withResolutionType(TaskResolutionType.Rejected)
                .withComment("Keep it until the new domain is live")
                .withPayload(rejectForm));

    assertEquals(
        TaskEntityStatus.Rejected, admin.tasks().get(request.getId().toString()).getStatus());
    assertTrue(openStatusRequests(admin, domain).isEmpty());
  }

  @Test
  void test_aLifecycleTransitionIsSavedOnlyWhenItIsMadeOnRequest(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String workflowName = "ALifecycle_" + ns.shortPrefix("automaticMove");
    // Sent as raw JSON: the typed request cannot carry a trigger the schema does not define.
    String transition =
        """
        [{"to": "Archived", "trigger": "%s",
          "conditions": "{\\"==\\":[1,1]}",
          "approval": {"assignees": ["owners"]}}]""";
    String filter = onlyEntityNamed(ns.shortPrefix("automaticMove"));
    String body =
        DEPRECATE_ON_REQUEST_PLAYBOOK.formatted(
            workflowName, filter, Entity.DOMAIN, transition.formatted("automatic"));
    // The same request made on request is well formed, so the trigger alone is refused.
    assertDoesNotThrow(
        () ->
            MAPPER.readValue(
                DEPRECATE_ON_REQUEST_PLAYBOOK.formatted(
                    workflowName, filter, Entity.DOMAIN, transition.formatted("onRequest")),
                CreateWorkflowDefinition.class));

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                admin
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.POST,
                        "/v1/governance/workflowDefinitions",
                        body,
                        RequestOptions.builder().build()));

    assertEquals(400, refused.getStatusCode(), refused.getMessage());
    OpenMetadataException missing =
        assertThrows(
            OpenMetadataException.class, () -> admin.workflowDefinitions().getByName(workflowName));
    assertEquals(404, missing.getStatusCode(), missing.getMessage());
  }

  @Test
  void test_approvedRequestToAStageTheLifecycleFilterExcludesEndsItsOnboardingApproval(
      TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = user1().client();
    String domainName = ns.shortPrefix("deprecateFiltered");
    // The lifecycle stops applying to the domain once it is Deprecated.
    String filter =
        MAPPER.writeValueAsString(
            MAPPER.writeValueAsString(
                Map.of(
                    "or",
                    List.of(
                        Map.of("!=", List.of(Map.of("var", "name"), domainName)),
                        Map.of("==", List.of(Map.of("var", "entityStatus"), "Deprecated"))))));
    WorkflowDefinition playbook =
        deployPlaybookWithFilter(
            admin, ns, filter, DEPRECATE_ON_REQUEST_PLAYBOOK, DEFAULT_TRANSITIONS);
    Domain domain = domainOwnedByUser1(admin, domainName);
    Task onboarding =
        awaitOpenApprovalTaskOf(ownerClient, domain.getFullyQualifiedName(), playbook.getId());

    Task request = requestStatus(admin, domain, "Deprecated", "Replaced by a newer domain");
    ownerClient
        .tasks()
        .resolve(
            request.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));

    await("the approved request to deprecate the domain and end its onboarding approval")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              assertEquals(
                  EntityStatus.DEPRECATED,
                  admin.domains().get(domain.getId().toString()).getEntityStatus());
              assertNotEquals(
                  TaskEntityStatus.Open,
                  admin.tasks().get(onboarding.getId().toString()).getStatus());
            });
  }

  private static boolean putStatusRequest(OpenMetadataClient client, String body) {
    boolean created;
    try {
      client
          .getHttpClient()
          .executeForString(HttpMethod.PUT, "/v1/tasks", body, RequestOptions.builder().build());
      created = true;
    } catch (OpenMetadataException refused) {
      assertEquals(400, refused.getStatusCode(), refused.getMessage());
      created = false;
    }
    return created;
  }

  private static List<Task> openStatusRequests(OpenMetadataClient admin, Domain domain)
      throws Exception {
    String response =
        admin
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/tasks?status=Open&type=StatusUpdate&limit=50&aboutEntity="
                    + URLEncoder.encode(domain.getFullyQualifiedName(), StandardCharsets.UTF_8),
                null,
                RequestOptions.builder().build());
    List<Task> open = new ArrayList<>();
    for (JsonNode task : MAPPER.readTree(response).path("data")) {
      open.add(MAPPER.treeToValue(task, Task.class));
    }
    return open;
  }

  private static void approveRequest(OpenMetadataClient approver, Task request) {
    approver
        .tasks()
        .resolve(
            request.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));
  }

  private static void awaitStage(OpenMetadataClient admin, Domain domain, EntityStatus stage) {
    await("the domain to reach " + stage.value())
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> admin.domains().get(domain.getId().toString()).getEntityStatus() == stage);
  }

  private Domain domainOwnedByUser1(OpenMetadataClient admin, String name) {
    EntityReference owner = user1().ref();
    return admin
        .domains()
        .create(
            new CreateDomain()
                .withName(name)
                .withDescription("Domain a user can request to deprecate")
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withOwners(List.of(owner)));
  }

  // Deployed before the domain is created, so the playbook owns the domain from its first edit.
  private WorkflowDefinition deployDeprecateOnRequestPlaybook(
      OpenMetadataClient admin, TestNamespace ns, String domainName) throws Exception {
    return deployPlaybook(
        admin, ns, domainName, DEPRECATE_ON_REQUEST_PLAYBOOK, DEFAULT_TRANSITIONS);
  }

  private WorkflowDefinition deployPlaybook(
      OpenMetadataClient admin,
      TestNamespace ns,
      String domainName,
      String playbook,
      String transitions)
      throws Exception {
    return deployPlaybookWithFilter(
        admin, ns, onlyEntityNamed(ns.shortPrefix(domainName)), playbook, transitions);
  }

  private WorkflowDefinition deployPlaybookWithFilter(
      OpenMetadataClient admin,
      TestNamespace ns,
      String filter,
      String playbook,
      String transitions)
      throws Exception {
    // The name sorts before other stage workflows, such as the seeded approval workflows, so this
    // playbook owns the entity's stage. It stays short: Flowable keeps the trigger's process
    // definition id, "<name>Trigger:<version>:<deployment>", within 64 characters.
    String workflowName = "ALifecycle_" + ns.shortPrefix();
    WorkflowDefinition created =
        admin
            .workflowDefinitions()
            .create(
                MAPPER.readValue(
                    playbook.formatted(workflowName, filter, Entity.DOMAIN, transitions),
                    CreateWorkflowDefinition.class));
    trackWorkflow(created.getName(), created.getId().toString());
    waitForWorkflowDeployment(admin, workflowName);
    return created;
  }

  private static List<String> requestableStages(
      OpenMetadataClient client, String entityType, UUID id) throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/metadata/types/lifecycleStages/%s/%s/requestableStages"
                    .formatted(entityType, id),
                null,
                RequestOptions.builder().build());
    return MAPPER.readValue(response, new TypeReference<List<String>>() {});
  }

  private static Task requestStatus(
      OpenMetadataClient client, Domain domain, String stage, String reason) {
    return client
        .tasks()
        .create(
            new CreateTask()
                .withCategory(TaskCategory.MetadataUpdate)
                .withType(TaskEntityType.StatusUpdate)
                .withAbout("<#E::domain::" + domain.getFullyQualifiedName() + ">")
                .withDescription(reason)
                .withPayload(Map.of("newStatus", stage, "reason", reason)));
  }

  /** An entity an approval workflow acts on, and how to read and edit its description. */
  private record ApprovalSubject(
      String fullyQualifiedName, Callable<String> description, Consumer<JsonNode> patch) {}

  private void approvalPublishesTheWorkflowsWrite(String entityType, TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String token = ns.shortPrefix();
    User reviewerUser =
        ns.trackRoot(
            Entity.USER,
            client
                .users()
                .create(
                    new CreateUser()
                        .withName("wf_test_reviewer_" + token)
                        .withEmail("wf_test_reviewer_" + token + "@example.com")
                        .withDisplayName("Test Reviewer")
                        .withPassword("password123")));
    OpenMetadataClient reviewerClient =
        SdkClients.createClient(reviewerUser.getName(), reviewerUser.getEmail(), new String[] {});

    // Every entity this row creates carries the token in its fully qualified name, and the trigger
    // admits only those, so the workflow never opens a task on another test's entity.
    String workflowName = "UnifiedApprovalWorkflow_" + token;
    String workflowJson =
        """
        {
          "name": "%s",
          "displayName": "Unified Approval Workflow",
          "description": "Custom approval workflow that writes the description once approved",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "entityTypes": ["%s"],
              "events": ["Created", "Updated"],
              "exclude": ["reviewers"],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "StartNode", "displayName": "Start"},
            {"type": "endEvent", "subType": "endEvent", "name": "EndNode", "displayName": "End"},
            {"type": "userTask", "subType": "userApprovalTask", "name": "UserApproval",
             "displayName": "User Approval",
             "config": {"assignees": {"addReviewers": true, "addOwners": false, "candidates": []},
                        "approvalThreshold": 1, "rejectionThreshold": 1},
             "input": ["relatedEntity"], "inputNamespaceMap": {"relatedEntity": "global"},
             "output": ["updatedBy"], "branches": ["true", "false"]},
            {"type": "automatedTask", "subType": "setEntityAttributeTask", "name": "SetDescription",
             "displayName": "Set Description",
             "config": {"fieldName": "description", "fieldValue": "Updated by Workflow"},
             "input": ["relatedEntity", "updatedBy"],
             "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "UserApproval"},
             "output": []}
          ],
          "edges": [
            {"from": "StartNode", "to": "UserApproval"},
            {"from": "UserApproval", "to": "SetDescription", "condition": "approve"},
            {"from": "SetDescription", "to": "EndNode"},
            {"from": "UserApproval", "to": "EndNode", "condition": "reject"}
          ],
          "config": {"storeStageStatus": true}
        }
        """
            .formatted(workflowName, entityType, ownEntitiesFilterJson(entityType, token));
    JsonNode created =
        MAPPER.readTree(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.POST,
                    BASE_PATH,
                    JsonUtils.readValue(workflowJson, CreateWorkflowDefinition.class),
                    RequestOptions.builder().build()));
    trackWorkflowFromJson(created);
    UUID workflowId = UUID.fromString(created.get("id").asText());
    // The entity is created after deployment, so its creation event starts a run.
    waitForWorkflowDeployment(client, workflowName);

    ApprovalSubject subject =
        createApprovalSubject(entityType, ns, token, reviewerUser.getEntityReference());
    approveAsReviewer(reviewerClient, reviewerUser, workflowId, subject, entityType);
    awaitWorkflowDescription(subject);

    subject
        .patch()
        .accept(
            MAPPER.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"Manually changed "
                    + entityType
                    + " description\"}]"));
    approveAsReviewer(reviewerClient, reviewerUser, workflowId, subject, entityType);
    awaitWorkflowDescription(subject);
  }

  // A follow-up update (e.g. adding data product assets) starts a new run that supersedes the open
  // task, so resolution acts on whichever task is current. A seeded approval workflow on the same
  // entity type (metrics) opens its own task for the reviewer, so this workflow's task is the one
  // resolved.
  private void approveAsReviewer(
      OpenMetadataClient reviewerClient,
      User reviewerUser,
      UUID workflowId,
      ApprovalSubject subject,
      String entityType) {
    ResolveTask resolveTask = new ResolveTask().withResolutionType(TaskResolutionType.Approved);
    await("approval task for " + entityType + " resolved")
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              Task task =
                  openApprovalTaskOfWorkflow(
                      reviewerClient,
                      subject.fullyQualifiedName(),
                      reviewerUser.getId(),
                      workflowId);
              assertNotNull(task, "Expected an open approval task for " + entityType);
              reviewerClient.tasks().resolve(task.getId().toString(), resolveTask);
            });
  }

  private static void awaitWorkflowDescription(ApprovalSubject subject) {
    await()
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(1))
        .pollDelay(Duration.ofMillis(500))
        .ignoreExceptions()
        .until(() -> "Updated by Workflow".equals(subject.description().call()));
  }

  private ApprovalSubject createApprovalSubject(
      String entityType, TestNamespace ns, String token, EntityReference reviewer)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    ApprovalSubject subject;
    switch (entityType) {
      case "dataContract" -> {
        Table table = approvalSubjectTable(ns, token, null);
        DataContract contract =
            client
                .dataContracts()
                .create(
                    new CreateDataContract()
                        .withName("wfcustom_datacontract_" + token)
                        .withDescription("Initial data contract description")
                        .withEntity(table.getEntityReference())
                        .withReviewers(List.of(reviewer)));
        subject =
            new ApprovalSubject(
                contract.getFullyQualifiedName(),
                () ->
                    client
                        .dataContracts()
                        .get(contract.getId().toString(), "description")
                        .getDescription(),
                patch -> client.dataContracts().patch(contract.getId(), patch));
      }
      case "tag" -> {
        Classification classification =
            ns.trackRoot(
                Entity.CLASSIFICATION,
                client
                    .classifications()
                    .create(
                        new CreateClassification()
                            .withName("cusapp_classification_" + token)
                            .withDescription("Test classification for workflow")));
        Tag tag =
            client
                .tags()
                .create(
                    new CreateTag()
                        .withName("cusapp_test_tag")
                        .withDescription("Initial tag description")
                        .withClassification(classification.getName())
                        .withReviewers(List.of(reviewer)));
        subject =
            new ApprovalSubject(
                tag.getFullyQualifiedName(),
                () -> client.tags().get(tag.getId().toString(), "description").getDescription(),
                patch -> client.tags().patch(tag.getId(), patch));
      }
      case "dataProduct" -> {
        Domain domain =
            ns.trackRoot(
                Entity.DOMAIN,
                client
                    .domains()
                    .create(
                        new CreateDomain()
                            .withName(ns.prefix("domain"))
                            .withDescription("Test domain for data products")
                            .withDomainType(CreateDomain.DomainType.AGGREGATE)));
        Table table = approvalSubjectTable(ns, token, domain);
        DataProduct dataProduct =
            client
                .dataProducts()
                .create(
                    new CreateDataProduct()
                        .withName("test_dataproduct_wfcustom_" + token)
                        .withDescription("Initial data product description")
                        .withDomains(List.of(domain.getFullyQualifiedName()))
                        .withReviewers(List.of(reviewer)));
        client
            .dataProducts()
            .bulkAddAssets(
                dataProduct.getFullyQualifiedName(),
                new BulkAssets().withAssets(List.of(table.getEntityReference())));
        subject =
            new ApprovalSubject(
                dataProduct.getFullyQualifiedName(),
                () ->
                    client
                        .dataProducts()
                        .get(dataProduct.getId().toString(), "description")
                        .getDescription(),
                patch -> client.dataProducts().patch(dataProduct.getId(), patch));
      }
      case "metric" -> {
        Metric metric =
            client
                .metrics()
                .create(
                    new CreateMetric()
                        .withName("test_metric_wfcustom_" + token)
                        .withDescription("Initial metric description")
                        .withMetricType(MetricType.COUNT)
                        .withUnitOfMeasurement(MetricUnitOfMeasurement.SIZE)
                        .withReviewers(List.of(reviewer)));
        subject =
            new ApprovalSubject(
                metric.getFullyQualifiedName(),
                () ->
                    client.metrics().get(metric.getId().toString(), "description").getDescription(),
                patch -> client.metrics().patch(metric.getId(), patch));
      }
      case "testCase" -> {
        Table table = approvalSubjectTable(ns, token, null);
        CreateTestDefinition createTestDef =
            new CreateTestDefinition()
                .withName("test_def")
                .withDescription("Test Def")
                .withEntityType(TestDefinitionEntityType.TABLE)
                .withTestPlatforms(List.of(TestPlatform.OPEN_METADATA));
        try {
          client.testDefinitions().create(createTestDef);
        } catch (OpenMetadataException alreadyThere) {
          LOG.debug("Test definition {} already exists", createTestDef.getName());
        }
        TestCase testCase =
            client
                .testCases()
                .create(
                    new CreateTestCase()
                        .withName("test_approval_testcase")
                        .withEntityLink("<#E::table::%s>".formatted(table.getFullyQualifiedName()))
                        .withDescription("Initial test case description")
                        .withReviewers(List.of(reviewer))
                        .withTestDefinition(createTestDef.getName()));
        subject =
            new ApprovalSubject(
                testCase.getFullyQualifiedName(),
                () ->
                    client
                        .testCases()
                        .get(testCase.getId().toString(), "description")
                        .getDescription(),
                patch -> client.testCases().patch(testCase.getId(), patch));
      }
      default -> throw new IllegalArgumentException("No approval subject for " + entityType);
    }
    return subject;
  }

  /** A table in a service named after the token, in {@code domain} when one is given. */
  private static Table approvalSubjectTable(TestNamespace ns, String token, Domain domain) {
    OpenMetadataClient client = SdkClients.adminClient();
    List<String> domains = domain == null ? null : List.of(domain.getFullyQualifiedName());
    DatabaseService dbService =
        ns.trackRoot(
            Entity.DATABASE_SERVICE,
            client
                .databaseServices()
                .create(
                    new CreateDatabaseService()
                        .withName("dbs_" + token)
                        .withServiceType(CreateDatabaseService.DatabaseServiceType.Mysql)
                        .withConnection(
                            new DatabaseConnection()
                                .withConfig(
                                    new MysqlConnection()
                                        .withHostPort("localhost:3306")
                                        .withUsername("test")
                                        .withAuthType(new basicAuth().withPassword("test"))))
                        .withDomains(domains)));
    Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName("db")
                    .withService(dbService.getFullyQualifiedName())
                    .withDescription("Test database for custom approval workflow")
                    .withDomains(domains));
    DatabaseSchema schema =
        client
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName("sc")
                    .withDatabase(database.getFullyQualifiedName())
                    .withDescription("Test schema for custom approval workflow"));
    return client
        .tables()
        .create(
            new CreateTable()
                .withName("cusapp_test_table")
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withDescription("Test table for data contract")
                .withColumns(
                    List.of(
                        new Column()
                            .withName("id")
                            .withDataType(ColumnDataType.INT)
                            .withDescription("ID column"),
                        new Column()
                            .withName("name")
                            .withDataType(ColumnDataType.STRING)
                            .withDescription("Name column")))
                .withDomains(domains));
  }

  private void deployHoldingPlaybook(
      OpenMetadataClient admin, String workflowName, String entityType, String entityName)
      throws Exception {
    WorkflowDefinition created =
        admin
            .workflowDefinitions()
            .create(
                MAPPER.readValue(
                    HOLDING_PLAYBOOK.formatted(
                        workflowName, entityType, onlyEntityNamed(entityName)),
                    CreateWorkflowDefinition.class));
    trackWorkflow(created.getName(), created.getId().toString());
    waitForWorkflowDeployment(admin, workflowName);
  }

  /** The trigger filter excludes what it matches, so only the named entity starts the workflow. */
  private static String onlyEntityNamed(String name) throws JsonProcessingException {
    return MAPPER.writeValueAsString(
        MAPPER.writeValueAsString(Map.of("!=", List.of(Map.of("var", "name"), name))));
  }

  private Task awaitOpenApprovalTaskOf(
      OpenMetadataClient client, String entityFqn, UUID workflowDefinitionId) {
    List<Task> found = new ArrayList<>();
    await("an open approval task for " + entityFqn + " from its workflow")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () -> {
              found.clear();
              listOpenApprovalTasks(client, entityFqn).getData().stream()
                  .filter(task -> workflowDefinitionId.equals(task.getWorkflowDefinitionId()))
                  .findFirst()
                  .ifPresent(found::add);
              return !found.isEmpty();
            });
    return found.getFirst();
  }

  private Task awaitOpenApprovalTask(OpenMetadataClient client, String entityFqn, UUID previous) {
    List<Task> found = new ArrayList<>();
    await("an open approval task for " + entityFqn)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () -> {
              found.clear();
              listOpenApprovalTasks(client, entityFqn).getData().stream()
                  .filter(task -> !task.getId().equals(previous))
                  .findFirst()
                  .ifPresent(found::add);
              return !found.isEmpty();
            });
    return found.getFirst();
  }

  @Test
  void test_rejectedApprovalAsksForARevisionAndTheNextEditResubmitsIt(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    User approver =
        client
            .users()
            .create(
                new CreateUser()
                    .withName("revision_approver_" + suffix)
                    .withEmail("revision_approver_" + suffix + "@example.com"));
    String domainName = "RevisionDomain_" + suffix;
    String workflowJson =
        """
            {
              "name": "%s",
              "displayName": "Revise and resubmit workflow",
              "description": "A rejected approval asks the owners to revise the domain",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["domain"],
                  "events": ["Created", "Updated"],
                  "exclude": ["entityStatus"],
                  "filter": {"domain": "{\\"!\\":{\\"in\\":[\\"%s\\",{\\"var\\":\\"name\\"}]}}"}
                },
                "output": ["relatedEntity", "updatedBy"]
              },
              "nodes": [
                {"name": "start", "type": "startEvent", "subType": "startEvent"},
                {
                  "name": "Resubmit",
                  "type": "automatedTask",
                  "subType": "collectMetadataTask",
                  "config": {"stage": "Unprocessed", "taskAssignees": "owners", "revision": "resubmit"},
                  "input": ["relatedEntity"],
                  "inputNamespaceMap": {"relatedEntity": "global"}
                },
                {
                  "name": "Approve",
                  "type": "userTask",
                  "subType": "userApprovalTask",
                  "config": {
                    "assignees": {
                      "addReviewers": false,
                      "addOwners": false,
                      "candidates": [
                        {"id": "%s", "type": "user", "fullyQualifiedName": "%s", "name": "%s"}
                      ]
                    },
                    "approvalThreshold": 1,
                    "rejectionThreshold": 1
                  },
                  "input": ["relatedEntity"],
                  "inputNamespaceMap": {"relatedEntity": "global"},
                  "output": ["updatedBy"],
                  "branches": ["true", "false"]
                },
                {
                  "name": "Revise",
                  "type": "automatedTask",
                  "subType": "collectMetadataTask",
                  "config": {"stage": "Unprocessed", "taskAssignees": "owners", "revision": "request"},
                  "input": ["relatedEntity"],
                  "inputNamespaceMap": {"relatedEntity": "global"}
                },
                {"name": "end", "type": "endEvent", "subType": "endEvent"}
              ],
              "edges": [
                {"from": "start", "to": "Resubmit"},
                {"from": "Resubmit", "to": "Approve"},
                {"from": "Approve", "to": "end", "condition": "approve"},
                {"from": "Approve", "to": "Revise", "condition": "reject"},
                {"from": "Revise", "to": "end"}
              ],
              "config": {"storeStageStatus": true}
            }
            """
            .formatted(
                "wf_reviseAndResubmit_" + suffix,
                domainName,
                approver.getId(),
                approver.getFullyQualifiedName(),
                approver.getName());
    WorkflowDefinition workflow =
        client
            .workflowDefinitions()
            .create(JsonUtils.readValue(workflowJson, CreateWorkflowDefinition.class));
    trackWorkflow(workflow.getName(), workflow.getId().toString());
    waitForWorkflowDeployment(client, workflow.getName());
    OpenMetadataClient approverClient =
        SdkClients.createClient(approver.getName(), approver.getEmail(), new String[] {});

    Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(domainName)
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("A domain whose approval is rejected")
                    .withOwners(List.of(user2().ref())));
    String fqn = domain.getFullyQualifiedName();
    Task first = awaitOpenApprovalTaskAssignedTo(client, fqn, approver.getId());
    approverClient
        .tasks()
        .resolve(
            first.getId().toString(),
            new ResolveTask()
                .withResolutionType(TaskResolutionType.Rejected)
                .withComment("Name a business owner first"));

    Task revision = awaitRevisionTask(client, fqn, TaskEntityStatus.Open);
    MetadataCompletionPayload asked =
        JsonUtils.convertValue(revision.getPayload(), MetadataCompletionPayload.class);
    assertEquals("Revise and resubmit", revision.getDisplayName());
    assertEquals("Name a business owner first", asked.getRevision().getComment());
    assertEquals(approver.getName(), asked.getRevision().getRequestedBy());
    assertEquals(
        List.of(user2().id()),
        revision.getAssignees().stream().map(EntityReference::getId).toList());
    assertTrue(listOrEmpty(revision.getAvailableTransitions()).isEmpty());

    client
        .domains()
        .patch(
            domain.getId().toString(),
            JsonUtils.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"Owned by sales\"}]"));
    Task second = awaitOpenApprovalTaskAssignedTo(client, fqn, approver.getId());
    assertNotEquals(first.getId(), second.getId());
    Task resubmitted = awaitRevisionTask(client, fqn, TaskEntityStatus.Completed);
    assertEquals(revision.getId(), resubmitted.getId());
    assertEquals("Resubmitted for approval", resubmitted.getResolution().getComment());

    approverClient
        .tasks()
        .resolve(
            second.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Rejected));
    Task reopened = awaitRevisionTask(client, fqn, TaskEntityStatus.Open);
    MetadataCompletionPayload askedAgain =
        JsonUtils.convertValue(reopened.getPayload(), MetadataCompletionPayload.class);
    assertEquals(revision.getId(), reopened.getId());
    assertNull(askedAgain.getRevision().getComment());
    assertEquals(approver.getName(), askedAgain.getRevision().getRequestedBy());
  }

  /** The asset's Revise and resubmit task once it reaches the status. */
  private Task awaitRevisionTask(OpenMetadataClient client, String fqn, TaskEntityStatus status) {
    return await("revise and resubmit task of %s to be %s".formatted(fqn, status))
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () ->
                client
                    .tasks()
                    .listWithFilters(
                        Map.of(
                            "limit",
                            "50",
                            "aboutEntity",
                            fqn,
                            "status",
                            status.value(),
                            "fields",
                            "assignees,payload,resolution"))
                    .getData()
                    .stream()
                    .filter(task -> task.getType() == TaskEntityType.MetadataCompletion)
                    .filter(task -> "Revise and resubmit".equals(task.getDisplayName()))
                    .findFirst()
                    .orElse(null),
            Objects::nonNull);
  }

  @Test
  void test_onlyTheAssigneesDecideAWorkflowApproval(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    User approver =
        client
            .users()
            .create(
                new CreateUser()
                    .withName("approver_" + suffix)
                    .withEmail("approver_" + suffix + "@example.com"));
    User reviewer =
        client
            .users()
            .create(
                new CreateUser()
                    .withName("reviewer_" + suffix)
                    .withEmail("reviewer_" + suffix + "@example.com"));
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName("AssigneeOnlyApproval_" + suffix)
                    .withDescription("Tags only the named approver can approve"));
    String workflowJson =
        """
            {
              "name": "%s",
              "displayName": "Named approver workflow",
              "description": "Only the named approver decides a new tag",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["tag"],
                  "events": ["Created"],
                  "exclude": [],
                  "filter": {"tag": "{\\\"!\\\":{\\\"in\\\":[\\\"%s\\\",{\\\"var\\\":\\\"fullyQualifiedName\\\"}]}}"}
                },
                "output": ["relatedEntity", "updatedBy"]
              },
              "nodes": [
                {"name": "start", "type": "startEvent", "subType": "startEvent"},
                {
                  "name": "SetInReview",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {"fieldName": "entityStatus", "fieldValue": "In Review"},
                  "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"}
                },
                {
                  "name": "Approve",
                  "type": "userTask",
                  "subType": "userApprovalTask",
                  "config": {
                    "assignees": {
                      "addReviewers": false,
                      "addOwners": false,
                      "candidates": [
                        {"id": "%s", "type": "user", "fullyQualifiedName": "%s", "name": "%s"}
                      ]
                    },
                    "approvalThreshold": 1,
                    "rejectionThreshold": 1
                  },
                  "input": ["relatedEntity"],
                  "inputNamespaceMap": {"relatedEntity": "global"},
                  "output": ["updatedBy"],
                  "branches": ["true", "false"]
                },
                {"name": "end", "type": "endEvent", "subType": "endEvent"}
              ],
              "edges": [
                {"from": "start", "to": "SetInReview"},
                {"from": "SetInReview", "to": "Approve"},
                {"from": "Approve", "to": "end", "condition": "approve"},
                {"from": "Approve", "to": "end", "condition": "reject"}
              ],
              "config": {"storeStageStatus": true}
            }
            """
            .formatted(
                "wf_assigneeOnlyApproval_" + suffix,
                classification.getName(),
                approver.getId(),
                approver.getFullyQualifiedName(),
                approver.getName());
    WorkflowDefinition workflow =
        client
            .workflowDefinitions()
            .create(JsonUtils.readValue(workflowJson, CreateWorkflowDefinition.class));
    trackWorkflow(workflow.getName(), workflow.getId().toString());
    waitForWorkflowDeployment(client, workflow.getName());

    Tag tag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("NeedsApproval")
                    .withClassification(classification.getName())
                    .withDescription("A tag whose reviewer is not the approver")
                    .withReviewers(List.of(reviewer.getEntityReference())));
    Task task =
        awaitOpenApprovalTaskAssignedTo(client, tag.getFullyQualifiedName(), approver.getId());
    ResolveTask approve = new ResolveTask().withResolutionType(TaskResolutionType.Approved);

    ForbiddenException refused =
        assertThrows(
            ForbiddenException.class,
            () -> client.tasks().resolve(task.getId().toString(), approve));
    assertEquals(403, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("is not an assignee of this approval"));

    // The tag is In Review and has a reviewer, but the workflow named the approver: the assignee
    // decides, whether or not they are also a reviewer.
    SdkClients.createClient(approver.getName(), approver.getEmail(), new String[] {})
        .tasks()
        .resolve(task.getId().toString(), approve);
    awaitApprovedApprovalTask(client, tag.getFullyQualifiedName());
  }

  /** Who an approval node asks: the contract's owners, its reviewers, or both. */
  private enum ApproverSource {
    OWNERS(true, false),
    REVIEWERS(false, true),
    OWNERS_AND_REVIEWERS(true, true);

    private final boolean addOwners;
    private final boolean addReviewers;

    ApproverSource(boolean addOwners, boolean addReviewers) {
      this.addOwners = addOwners;
      this.addReviewers = addReviewers;
    }
  }

  private static Stream<Arguments> approverSourcesAndEmptyAssigneeStrategies() {
    return Stream.of(ApproverSource.values())
        .flatMap(
            source ->
                Stream.of(EmptyAssigneeStrategy.values())
                    .map(strategy -> Arguments.of(source, strategy)));
  }

  /**
   * A vote that does not decide the approval leaves the workflow where it is, so it records no task
   * status update; the deciding vote records exactly one, Open to Approved, and no Cancelled update
   * before it (ADR:2026-12-09-resolving-a-task-is-never-cancelled-by-its-own-entity-change).
   */
  @Test
  void test_aContractApprovalNeedingTwoVotesRecordsOnlyTheDecidingOne(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    User firstReviewer = createPlainUser(admin, "firstReviewer");
    User secondReviewer = createPlainUser(admin, "secondReviewer");
    DataContract contract =
        createContract(
            ns,
            List.of(),
            List.of(firstReviewer.getEntityReference(), secondReviewer.getEntityReference()));
    createContractReviewWorkflow(
        contract, CONTRACT_REVIEW_DECISION.formatted(2, ""), CONTRACT_REVIEW_DECISION_EDGES);
    Task task = submitContractForReview(admin, contract, firstReviewer);

    long firstVoteAt = System.currentTimeMillis();
    approveAs(firstReviewer, task);
    await("the first vote records no task update")
        .during(Duration.ofSeconds(5))
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> assertEquals(List.of(), taskStatusesRecordedSince(task.getId(), firstVoteAt)));
    assertEquals(TaskEntityStatus.Open, admin.tasks().get(task.getId().toString()).getStatus());

    long decidingVoteAt = System.currentTimeMillis();
    approveAs(secondReviewer, task);
    awaitTaskStatusesRecordedSince(task, decidingVoteAt, TaskEntityStatus.Approved);
  }

  /**
   * A transition that resolves nothing but ends the workflow with the contract back in Draft leaves
   * the task with no outcome of its own, so leaving review still closes it, after the resolution.
   */
  @Test
  void test_aTransitionThatLeavesReviewWithoutAnOutcomeStillClosesTheTask(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    User reviewer = createPlainUser(admin, "reviewer");
    DataContract contract = createContract(ns, List.of(), List.of(reviewer.getEntityReference()));
    createContractReviewWorkflow(
        contract,
        CONTRACT_REVIEW_DECISION.formatted(
                1,
                """
            "transitionMetadata": [
              {"id": "approve", "label": "Approve", "targetStageId": "approved", "targetTaskStatus": "Approved", "resolutionType": "Approved"},
              {"id": "reject", "label": "Reject", "targetStageId": "rejected", "targetTaskStatus": "Rejected", "resolutionType": "Rejected"},
              {"id": "sendBack", "label": "Send back", "targetStageId": "draft", "targetTaskStatus": "InProgress"}
            ],""")
            + CONTRACT_SEND_BACK_TO_DRAFT_NODE,
        CONTRACT_REVIEW_DECISION_EDGES
            + """
            ,
            {"from": "ReviewContract", "to": "SetDraft", "condition": "sendBack"},
            {"from": "SetDraft", "to": "EndNode"}""");
    Task task = submitContractForReview(admin, contract, reviewer);

    long sentBackAt = System.currentTimeMillis();
    SdkClients.createClient(reviewer.getName(), reviewer.getEmail(), new String[] {})
        .tasks()
        .resolve(task.getId().toString(), new ResolveTask().withTransitionId("sendBack"));

    awaitTaskStatusesRecordedSince(task, sentBackAt, TaskEntityStatus.Cancelled);
    assertEquals(
        EntityStatus.DRAFT,
        admin.dataContracts().get(contract.getId().toString()).getEntityStatus());
  }

  /**
   * A parallel gateway runs the node after it on the workflow engine's own thread, so the contract
   * may leave review while the resolution is still in progress; the task still records only its
   * outcome.
   */
  @Test
  void test_anApprovalThatSetsTheStatusAfterAParallelGatewayRecordsOnlyTheDecision(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    User reviewer = createPlainUser(admin, "reviewer");
    DataContract contract = createContract(ns, List.of(), List.of(reviewer.getEntityReference()));
    createContractReviewWorkflow(
        contract,
        CONTRACT_REVIEW_DECISION.formatted(1, "")
            + """
            ,
            {"name": "Fork", "displayName": "Fork", "type": "gateway", "subType": "parallelGateway"}""",
        """
        {"from": "ReviewContract", "to": "Fork", "condition": "approve"},
        {"from": "Fork", "to": "SetApproved"},
        {"from": "ReviewContract", "to": "SetRejected", "condition": "reject"},
        {"from": "SetApproved", "to": "EndNode"},
        {"from": "SetRejected", "to": "EndNode"}""");
    Task task = submitContractForReview(admin, contract, reviewer);

    long approvedAt = System.currentTimeMillis();
    approveAs(reviewer, task);

    awaitTaskStatusesRecordedSince(task, approvedAt, TaskEntityStatus.Approved);
    await("the contract to be approved")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertEquals(
                    EntityStatus.APPROVED,
                    admin.dataContracts().get(contract.getId().toString()).getEntityStatus()));
  }

  /**
   * The contract review nodes after the start: In Review, the reviewers' decision, and the status
   * each outcome sets. {@code %1$d} is the approval threshold, {@code %2$s} extra review config.
   */
  private static final String CONTRACT_REVIEW_DECISION =
      """
      {"name": "StartNode", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
      {"name": "EndNode", "displayName": "End", "type": "endEvent", "subType": "endEvent"},
      {
        "name": "SetInReview", "displayName": "In Review", "type": "automatedTask",
        "subType": "setEntityAttributeTask",
        "config": {"fieldName": "status", "fieldValue": "In Review"},
        "inputNamespaceMap": {"relatedEntity": "global"}
      },
      {
        "name": "ReviewContract", "displayName": "Review Contract", "type": "userTask",
        "subType": "userApprovalTask",
        "config": {
          %2$s
          "assignees": {"addOwners": false, "addReviewers": true, "candidates": []},
          "approvalThreshold": %1$d,
          "rejectionThreshold": 1
        },
        "input": ["relatedEntity"],
        "inputNamespaceMap": {"relatedEntity": "global"},
        "output": ["updatedBy"],
        "branches": ["true", "false"]
      },
      {
        "name": "SetApproved", "displayName": "Approved", "type": "automatedTask",
        "subType": "setEntityAttributeTask",
        "config": {"fieldName": "status", "fieldValue": "Approved"},
        "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "ReviewContract"}
      },
      {
        "name": "SetRejected", "displayName": "Rejected", "type": "automatedTask",
        "subType": "setEntityAttributeTask",
        "config": {"fieldName": "status", "fieldValue": "Rejected"},
        "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "ReviewContract"}
      }""";

  private static final String CONTRACT_SEND_BACK_TO_DRAFT_NODE =
      """
      ,
      {
        "name": "SetDraft", "displayName": "Draft", "type": "automatedTask",
        "subType": "setEntityAttributeTask",
        "config": {"fieldName": "status", "fieldValue": "Draft"},
        "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "ReviewContract"}
      }""";

  private static final String CONTRACT_REVIEW_DECISION_EDGES =
      """
      {"from": "ReviewContract", "to": "SetApproved", "condition": "approve"},
      {"from": "ReviewContract", "to": "SetRejected", "condition": "reject"},
      {"from": "SetApproved", "to": "EndNode"},
      {"from": "SetRejected", "to": "EndNode"}""";

  /** Deploys a review workflow for {@code contract} alone, run by edits to the contract. */
  private void createContractReviewWorkflow(DataContract contract, String nodes, String edges)
      throws Exception {
    assertWorkflowEventConsumerIsActive(SdkClients.adminClient());
    String workflowName = "contractReview" + UUID.randomUUID().toString().substring(0, 8);
    String onlyThisContract =
        "{\"!=\":[{\"var\":\"fullyQualifiedName\"},\"%s\"]}"
            .formatted(contract.getFullyQualifiedName());
    String json =
        """
        {
          "name": "%s",
          "description": "Reviewers decide data contract edits",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "entityTypes": ["dataContract"],
              "events": ["Updated"],
              "exclude": ["entityStatus", "reviewers"],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [%s],
          "edges": [
            {"from": "StartNode", "to": "SetInReview"},
            {"from": "SetInReview", "to": "ReviewContract"},
            %s
          ]
        }
        """
            .formatted(
                workflowName,
                JsonUtils.pojoToJson(Map.of("dataContract", onlyThisContract)),
                nodes,
                edges);
    JsonNode created =
        MAPPER.readTree(
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(
                    HttpMethod.POST,
                    BASE_PATH,
                    JsonUtils.readValue(json, CreateWorkflowDefinition.class),
                    RequestOptions.builder().build()));
    trackWorkflowFromJson(created);
    waitForWorkflowDeployment(SdkClients.adminClient(), workflowName);
  }

  /** An admin edit puts the contract In Review and opens its approval task. */
  private Task submitContractForReview(
      OpenMetadataClient admin, DataContract contract, User reviewer) throws Exception {
    admin
        .dataContracts()
        .patch(
            contract.getId().toString(),
            MAPPER.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"to review\"}]"));
    Task task =
        awaitOpenApprovalTaskAssignedTo(admin, contract.getFullyQualifiedName(), reviewer.getId());
    assertEquals(
        EntityStatus.IN_REVIEW,
        admin.dataContracts().get(contract.getId().toString()).getEntityStatus());
    return task;
  }

  private static void approveAs(User reviewer, Task task) {
    SdkClients.createClient(reviewer.getName(), reviewer.getEmail(), new String[] {})
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));
  }

  /** Waits until the task's status updates since {@code since} are exactly one, to {@code to}. */
  private static void awaitTaskStatusesRecordedSince(
      Task task, long since, TaskEntityStatus expected) {
    await("one task update, to " + expected)
        .during(Duration.ofSeconds(5))
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertEquals(
                    List.of(expected.value()), taskStatusesRecordedSince(task.getId(), since)));
  }

  /** The task statuses written by every task update event recorded since {@code since}. */
  private static List<String> taskStatusesRecordedSince(UUID taskId, long since) {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("entityUpdated", Entity.TASK)
            .queryParam("timestamp", Long.toString(since))
            .queryParam("limit", "1000")
            .build();
    JsonNode events =
        JsonUtils.readTree(
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(HttpMethod.GET, "/v1/events", null, options));
    List<String> statuses = new ArrayList<>();
    for (JsonNode event : events.path("data")) {
      if (taskId.toString().equals(event.path("entityId").asText())) {
        statuses.addAll(statusesChangedBy(event));
      }
    }
    return statuses;
  }

  private static List<String> statusesChangedBy(JsonNode event) {
    List<String> statuses = new ArrayList<>();
    for (JsonNode change : event.path("changeDescription").path("fieldsUpdated")) {
      if (TASK_STATUS_FIELD.equals(change.path("name").asText())) {
        statuses.add(change.path("newValue").asText());
      }
    }
    return statuses;
  }

  private static final String TASK_STATUS_FIELD = "status";

  @ParameterizedTest(name = "{0} / {1}")
  @MethodSource("approverSourcesAndEmptyAssigneeStrategies")
  void test_editorWhoIsTheOnlyApproverIsNeverAskedToApprove(
      ApproverSource source, EmptyAssigneeStrategy strategy, TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    User steward = createPlainUser(admin, "steward");
    // The steward owns and reviews the contract, so every source resolves to the steward alone.
    DataContract contract =
        createContract(
            ns, List.of(steward.getEntityReference()), List.of(steward.getEntityReference()));
    String workflowName = createContractApprovalWorkflow(contract, source, strategy);

    editDescriptionAs(steward, contract);

    switch (strategy) {
      case NONE -> {
        // Nobody else can approve, so the node approves instead of asking the steward.
        JsonNode instance =
            awaitInstanceEndedFor(admin, workflowName, contract.getFullyQualifiedName());
        assertEquals(
            WorkflowInstance.WorkflowStatus.FINISHED.value(),
            instance.path("status").asText(),
            instance.toString());
        assertTrue(
            listOpenApprovalTasks(admin, contract.getFullyQualifiedName()).getData().isEmpty(),
            "no approval task may be opened for the steward's own edit");
      }
      case ASSIGN_ADMINS -> {
        UUID adminId = admin.users().getByName("admin").getId();
        Task task =
            awaitOpenApprovalTaskAssignedTo(admin, contract.getFullyQualifiedName(), adminId);
        assertFalse(assigneeNames(task).contains(steward.getName()), assigneeNames(task)::toString);
      }
      case WAIT -> {
        Task task = awaitOpenApprovalTask(admin, contract.getFullyQualifiedName());
        assertTrue(assigneeNames(task).isEmpty(), assigneeNames(task)::toString);
      }
    }
  }

  private static Stream<Arguments> editorLeftOffCases() {
    return Stream.concat(
        approverSourcesAndEmptyAssigneeStrategies()
            .map(
                arguments ->
                    Arguments.of(Entity.DATA_CONTRACT, arguments.get()[0], arguments.get()[1])),
        Stream.of(
            Arguments.of(
                Entity.CLASSIFICATION, ApproverSource.REVIEWERS, EmptyAssigneeStrategy.NONE)));
  }

  /**
   * The editor of an entity is left off its approval when someone else can approve. One row per
   * approver source and empty-assignee strategy on a data contract, and one on a classification
   * whose editor is an administrator with a dotted name among its reviewers.
   */
  @ParameterizedTest(name = "{0} / {1} / {2}")
  @MethodSource("editorLeftOffCases")
  void test_editorIsLeftOffTheApprovalWhenSomeoneElseCanApprove(
      String entityType, ApproverSource source, EmptyAssigneeStrategy strategy, TestNamespace ns)
      throws Exception {
    if (Entity.CLASSIFICATION.equals(entityType)) {
      editorIsLeftOffAClassificationApproval(ns);
    } else {
      editorIsLeftOffAContractApproval(source, strategy, ns);
    }
  }

  private void editorIsLeftOffAContractApproval(
      ApproverSource source, EmptyAssigneeStrategy strategy, TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    User steward = createPlainUser(admin, "steward");
    User colleague = createPlainUser(admin, "colleague");
    EntityReference stewardRef = steward.getEntityReference();
    EntityReference colleagueRef = colleague.getEntityReference();
    // The steward stays an owner so they may edit; the colleague is reachable through each source.
    List<EntityReference> owners =
        source == ApproverSource.REVIEWERS
            ? List.of(stewardRef)
            : List.of(stewardRef, colleagueRef);
    List<EntityReference> reviewers =
        source == ApproverSource.OWNERS ? List.of() : List.of(stewardRef, colleagueRef);
    DataContract contract = createContract(ns, owners, reviewers);
    createContractApprovalWorkflow(contract, source, strategy);

    editDescriptionAs(steward, contract);

    Task task =
        awaitOpenApprovalTaskAssignedTo(admin, contract.getFullyQualifiedName(), colleague.getId());
    assertEquals(Set.of(colleague.getName()), assigneeNames(task));
  }

  /**
   * The editor's name holds a dot, so OpenMetadata quotes it in the assignee entity links while the
   * change event carries the raw name: the comparison must quote the name before comparing.
   */
  private void editorIsLeftOffAClassificationApproval(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);
    String uniqueSuffix = String.valueOf(System.currentTimeMillis());

    // user1 is an administrator so it may set the reviewers it is then one of.
    User user1 =
        ns.trackRoot(
            Entity.USER,
            client
                .users()
                .create(
                    new CreateUser()
                        .withName("approver1." + uniqueSuffix)
                        .withEmail("approver1." + uniqueSuffix + "@example.com")
                        .withDisplayName("Test Approver 1")
                        .withIsAdmin(true)));
    User user2 = ns.trackRoot(Entity.USER, createPlainUser(client, "approver2_" + uniqueSuffix));
    User user3 = ns.trackRoot(Entity.USER, createPlainUser(client, "approver3_" + uniqueSuffix));

    Classification classification =
        ns.trackRoot(
            Entity.CLASSIFICATION,
            client
                .classifications()
                .create(
                    new CreateClassification()
                        .withName(ns.prefix("test_classification"))
                        .withDisplayName("Test Classification for Self-Approval")
                        .withDescription("Classification to test self-approval prevention")));

    String workflowName = "SelfApprovalPreventionWorkflow" + ns.uniqueShortId();
    String workflowJson =
        """
        {
          "name": "%s",
          "displayName": "Self-Approval Prevention Test Workflow",
          "description": "Workflow testing prevention of self-approval",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "entityTypes": ["classification"],
              "events": ["Updated"],
              "exclude": [],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
            {"name": "setStatusInReview", "displayName": "Set Status In Review",
             "type": "automatedTask", "subType": "setEntityAttributeTask",
             "config": {"fieldName": "entityStatus", "fieldValue": "In Review"},
             "input": ["relatedEntity", "updatedBy"],
             "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"}, "output": []},
            {"name": "ApprovalTask", "displayName": "Approval Task", "type": "userTask",
             "subType": "userApprovalTask",
             "config": {"assignees": {"addReviewers": true, "addOwners": false, "candidates": []}},
             "input": ["relatedEntity"], "inputNamespaceMap": {"relatedEntity": "global"},
             "output": ["result"], "branches": ["true", "false"]},
            {"name": "setStatusApproved", "displayName": "Set Status Approved",
             "type": "automatedTask", "subType": "setEntityAttributeTask",
             "config": {"fieldName": "entityStatus", "fieldValue": "Approved"},
             "input": ["relatedEntity", "updatedBy"],
             "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"}, "output": []},
            {"name": "setStatusRejected", "displayName": "Set Status Rejected",
             "type": "automatedTask", "subType": "setEntityAttributeTask",
             "config": {"fieldName": "entityStatus", "fieldValue": "Rejected"},
             "input": ["relatedEntity", "updatedBy"],
             "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"}, "output": []},
            {"name": "endApproved", "displayName": "End Approved", "type": "endEvent", "subType": "endEvent"},
            {"name": "endRejected", "displayName": "End Rejected", "type": "endEvent", "subType": "endEvent"}
          ],
          "edges": [
            {"from": "start", "to": "setStatusInReview"},
            {"from": "setStatusInReview", "to": "ApprovalTask"},
            {"from": "ApprovalTask", "to": "setStatusApproved", "condition": "approve"},
            {"from": "ApprovalTask", "to": "setStatusRejected", "condition": "reject"},
            {"from": "setStatusApproved", "to": "endApproved"},
            {"from": "setStatusRejected", "to": "endRejected"}
          ],
          "config": {"storeStageStatus": false}
        }
        """
            .formatted(
                workflowName,
                ownEntitiesFilterJson(
                    Entity.CLASSIFICATION, classification.getFullyQualifiedName()));
    JsonNode workflowCreated =
        MAPPER.readTree(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.POST,
                    BASE_PATH,
                    JsonUtils.readValue(workflowJson, CreateWorkflowDefinition.class),
                    RequestOptions.builder().build()));
    trackWorkflowFromJson(workflowCreated);
    waitForWorkflowDeployment(client, workflowName);

    // user1 edits the classification and makes itself one of its three reviewers.
    OpenMetadataClient user1Client =
        SdkClients.createClient(user1.getEmail(), user1.getEmail(), new String[] {"admin"});
    String reviewer =
        "{\"id\":\"%s\",\"type\":\"user\",\"name\":\"%s\",\"fullyQualifiedName\":\"%s\"}";
    String patch =
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"Updated description to trigger workflow\"},"
            + "{\"op\":\"add\",\"path\":\"/reviewers\",\"value\":["
            + Stream.of(user1, user2, user3)
                .map(
                    user ->
                        reviewer.formatted(
                            user.getId(),
                            user.getName(),
                            user.getFullyQualifiedName().replace("\"", "\\\"")))
                .collect(Collectors.joining(","))
            + "]}]";
    user1Client.classifications().patch(classification.getId(), MAPPER.readTree(patch));

    String classificationFqn = classification.getFullyQualifiedName();
    await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              ListResponse<Task> tasks = listOpenApprovalTasks(client, classificationFqn);
              assertFalse(
                  tasks.getData().isEmpty(), "Expected to find approval task for classification");
              List<String> assigneeNames =
                  tasks.getData().getFirst().getAssignees().stream()
                      .map(EntityReference::getName)
                      .toList();
              assertFalse(
                  assigneeNames.contains(user1.getName()),
                  "User1 (updater) should NOT be in assignees");
              assertTrue(assigneeNames.contains(user2.getName()), "User2 should be in assignees");
              assertTrue(assigneeNames.contains(user3.getName()), "User3 should be in assignees");
            });
  }

  @Test
  void test_secondApprovalStepWithNobodyToAskApprovesOnItsOwn(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    User steward = createPlainUser(admin, "steward");
    User colleague = createPlainUser(admin, "colleague");
    // The colleague is the other owner, so the owners step asks them. The step that follows asks
    // no owners, reviewers or named users, so it has nobody to ask.
    DataContract contract =
        createContract(
            ns, List.of(steward.getEntityReference(), colleague.getEntityReference()), List.of());
    String workflowName = createTwoStepContractApprovalWorkflow(contract);

    editDescriptionAs(steward, contract);
    Task ownersTask =
        awaitOpenApprovalTaskAssignedTo(admin, contract.getFullyQualifiedName(), colleague.getId());
    SdkClients.createClient(colleague.getName(), colleague.getEmail(), new String[] {})
        .tasks()
        .resolve(
            ownersTask.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));

    // The first step's task id stays in the run; the second step must still approve under "none"
    // instead of opening a task for the asset's owners.
    JsonNode instance =
        awaitInstanceEndedFor(admin, workflowName, contract.getFullyQualifiedName());
    assertEquals(
        WorkflowInstance.WorkflowStatus.FINISHED.value(),
        instance.path("status").asText(),
        instance.toString());
    assertTrue(
        listOpenApprovalTasks(admin, contract.getFullyQualifiedName()).getData().isEmpty(),
        "the second step has nobody to ask, so it must not open a task");
  }

  /**
   * An approval step whose reviewers resolve to nobody takes its approve branch: the data product
   * has no reviewers, so the step approves on its own and the approve branch sets its status.
   */
  @Test
  void test_AutoApprovalForEntitiesWithoutReviewers(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    assertWorkflowEventConsumerIsActive(client);
    Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("autoApproveDomain"))
                    .withDescription("Domain of a data product without reviewers")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE));
    DataProduct dataProduct =
        client
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(ns.prefix("autoApproveProduct"))
                    .withDescription("Data product without reviewers")
                    .withReviewers(List.of())
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    assertNotEquals(
        EntityStatus.APPROVED,
        client
            .dataProducts()
            .getByName(dataProduct.getFullyQualifiedName(), "entityStatus")
            .getEntityStatus());

    String workflowName = "autoApproval" + ns.uniqueShortId();
    String json =
        """
        {
          "name": "%s",
          "description": "Approval of data products that have no reviewers",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "entityTypes": ["dataProduct"],
              "events": ["Updated"],
              "exclude": ["reviewers"],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "StartNode"},
            {
              "type": "userTask",
              "subType": "userApprovalTask",
              "name": "UserApproval",
              "config": {
                "assignees": {"addReviewers": true, "addOwners": false, "candidates": []},
                "approvalThreshold": 1,
                "rejectionThreshold": 1
              },
              "input": ["relatedEntity"],
              "inputNamespaceMap": {"relatedEntity": "global"},
              "output": ["updatedBy"],
              "branches": ["true", "false"]
            },
            {
              "type": "automatedTask",
              "subType": "setEntityAttributeTask",
              "name": "SetStatusApproved",
              "config": {"fieldName": "entityStatus", "fieldValue": "Approved"},
              "input": ["relatedEntity", "updatedBy"],
              "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "UserApproval"},
              "output": []
            },
            {"type": "endEvent", "subType": "endEvent", "name": "EndApproved"},
            {"type": "endEvent", "subType": "endEvent", "name": "EndRejected"}
          ],
          "edges": [
            {"from": "StartNode", "to": "UserApproval"},
            {"from": "UserApproval", "to": "SetStatusApproved", "condition": "approve"},
            {"from": "SetStatusApproved", "to": "EndApproved"},
            {"from": "UserApproval", "to": "EndRejected", "condition": "reject"}
          ],
          "config": {"storeStageStatus": false}
        }
        """
            .formatted(
                workflowName,
                ownEntitiesFilterJson(Entity.DATA_PRODUCT, dataProduct.getFullyQualifiedName()));
    createWorkflow((ObjectNode) MAPPER.readTree(json), workflowName);

    client
        .dataProducts()
        .patch(
            dataProduct.getId(),
            MAPPER.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"edited\"}]"));

    await("data product " + dataProduct.getName() + " approved by the approve branch")
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () ->
                assertEquals(
                    EntityStatus.APPROVED,
                    client
                        .dataProducts()
                        .getByName(dataProduct.getFullyQualifiedName(), "entityStatus")
                        .getEntityStatus()));
    assertTrue(
        listOpenApprovalTasks(client, dataProduct.getFullyQualifiedName()).getData().isEmpty(),
        "a data product without reviewers must not get an approval task");
  }

  @Test
  void test_taskWithoutAssigneesNeverFallsBackToItsCreator(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    User steward = createPlainUser(admin, "steward");
    User colleague = createPlainUser(admin, "colleague");
    DataContract contract =
        createContract(
            ns, List.of(steward.getEntityReference(), colleague.getEntityReference()), List.of());

    Task task =
        SdkClients.createClient(steward.getName(), steward.getEmail(), new String[] {})
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("owner-fallback"))
                    .withCategory(TaskCategory.MetadataUpdate)
                    .withType(TaskEntityType.DescriptionUpdate)
                    .withAbout(
                        "<#E::dataContract::%s>".formatted(contract.getFullyQualifiedName())));

    // With no assignees given, the task goes to the contract's owners, never to the steward who
    // filed it: a filer cannot resolve their own task.
    assertEquals(Set.of(colleague.getName()), assigneeNames(task));
  }

  private static User createPlainUser(OpenMetadataClient admin, String role) {
    String name = "%s_%s".formatted(role, UUID.randomUUID().toString().substring(0, 8));
    return admin
        .users()
        .create(
            new CreateUser()
                .withName(name)
                .withEmail(name + "@example.com")
                .withPassword("password123"));
  }

  private static DataContract createContract(
      TestNamespace ns, List<EntityReference> owners, List<EntityReference> reviewers) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    return SdkClients.adminClient()
        .dataContracts()
        .create(
            new CreateDataContract()
                .withName("contract_" + UUID.randomUUID().toString().substring(0, 8))
                .withDescription("initial")
                .withEntity(table.getEntityReference())
                .withOwners(owners)
                .withReviewers(reviewers));
  }

  private String createContractApprovalWorkflow(
      DataContract contract, ApproverSource source, EmptyAssigneeStrategy strategy)
      throws Exception {
    assertWorkflowEventConsumerIsActive(SdkClients.adminClient());
    String workflowName = "editorApproval" + UUID.randomUUID().toString().substring(0, 8);
    String onlyThisContract =
        "{\"!=\":[{\"var\":\"fullyQualifiedName\"},\"%s\"]}"
            .formatted(contract.getFullyQualifiedName());
    String json =
        """
        {
          "name": "%s",
          "description": "Approval of data contract edits",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "entityTypes": ["dataContract"],
              "events": ["Updated"],
              "exclude": ["reviewers"],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "StartNode"},
            {"type": "endEvent", "subType": "endEvent", "name": "EndNode"},
            {
              "type": "userTask",
              "subType": "userApprovalTask",
              "name": "EditApproval",
              "config": {
                "assignees": {
                  "addOwners": %s,
                  "addReviewers": %s,
                  "candidates": [],
                  "emptyAssigneeStrategy": "%s"
                },
                "approvalThreshold": 1,
                "rejectionThreshold": 1
              },
              "input": ["relatedEntity"],
              "inputNamespaceMap": {"relatedEntity": "global"},
              "output": ["updatedBy"],
              "branches": ["true", "false"]
            }
          ],
          "edges": [
            {"from": "StartNode", "to": "EditApproval"},
            {"from": "EditApproval", "to": "EndNode", "condition": "approve"},
            {"from": "EditApproval", "to": "EndNode", "condition": "reject"}
          ]
        }
        """
            .formatted(
                workflowName,
                JsonUtils.pojoToJson(Map.of("dataContract", onlyThisContract)),
                source.addOwners,
                source.addReviewers,
                strategy.value());
    createWorkflow((ObjectNode) MAPPER.readTree(json), workflowName);
    return workflowName;
  }

  private String createTwoStepContractApprovalWorkflow(DataContract contract) throws Exception {
    assertWorkflowEventConsumerIsActive(SdkClients.adminClient());
    String workflowName = "twoStepApproval" + UUID.randomUUID().toString().substring(0, 8);
    String onlyThisContract =
        "{\"!=\":[{\"var\":\"fullyQualifiedName\"},\"%s\"]}"
            .formatted(contract.getFullyQualifiedName());
    String json =
        """
        {
          "name": "%s",
          "description": "Owners approve, then a step that asks nobody",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "entityTypes": ["dataContract"],
              "events": ["Updated"],
              "exclude": ["reviewers"],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "StartNode"},
            {"type": "endEvent", "subType": "endEvent", "name": "EndNode"},
            {
              "type": "userTask",
              "subType": "userApprovalTask",
              "name": "OwnersApproval",
              "config": {
                "assignees": {"addOwners": true, "addReviewers": false, "candidates": []},
                "approvalThreshold": 1,
                "rejectionThreshold": 1
              },
              "input": ["relatedEntity"],
              "inputNamespaceMap": {"relatedEntity": "global"},
              "output": ["updatedBy"],
              "branches": ["true", "false"]
            },
            {
              "type": "userTask",
              "subType": "userApprovalTask",
              "name": "NobodyToAskApproval",
              "config": {
                "assignees": {
                  "addOwners": false,
                  "addReviewers": false,
                  "candidates": [],
                  "emptyAssigneeStrategy": "none"
                },
                "approvalThreshold": 1,
                "rejectionThreshold": 1
              },
              "input": ["relatedEntity"],
              "inputNamespaceMap": {"relatedEntity": "global"},
              "output": ["updatedBy"],
              "branches": ["true", "false"]
            }
          ],
          "edges": [
            {"from": "StartNode", "to": "OwnersApproval"},
            {"from": "OwnersApproval", "to": "NobodyToAskApproval", "condition": "approve"},
            {"from": "OwnersApproval", "to": "EndNode", "condition": "reject"},
            {"from": "NobodyToAskApproval", "to": "EndNode", "condition": "approve"},
            {"from": "NobodyToAskApproval", "to": "EndNode", "condition": "reject"}
          ]
        }
        """
            .formatted(
                workflowName, JsonUtils.pojoToJson(Map.of("dataContract", onlyThisContract)));
    createWorkflow((ObjectNode) MAPPER.readTree(json), workflowName);
    return workflowName;
  }

  private static void editDescriptionAs(User editor, DataContract contract) throws Exception {
    SdkClients.createClient(editor.getName(), editor.getEmail(), new String[] {})
        .dataContracts()
        .patch(
            contract.getId().toString(),
            MAPPER.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"edited by %s\"}]"
                    .formatted(editor.getName())));
  }

  private static Set<String> assigneeNames(Task task) {
    return listOrEmpty(task.getAssignees()).stream()
        .map(EntityReference::getName)
        .collect(Collectors.toSet());
  }

  // The open approval step of a task assigned to reviewers follows a reviewer change
  // (ADR:2026-12-09-derived-task-assignees-follow-the-entity).
  @Test
  void test_reviewerChangeMovesApprovalTaskToTheNewReviewer(TestNamespace ns) throws Exception {
    LOG.info("Starting test_reviewerChangeMovesApprovalTaskToTheNewReviewer");

    OpenMetadataClient client = SdkClients.adminClient();
    String suffix = UUID.randomUUID().toString().substring(0, 8);

    // Create reviewer users for this test
    CreateUser createReviewer1 =
        new CreateUser()
            .withName("testReviewer1_" + suffix)
            .withEmail("testReviewer1_" + suffix + "@example.com")
            .withDisplayName("Test Reviewer 1");
    User reviewer1 = client.users().create(createReviewer1);
    EntityReference reviewer1Ref = reviewer1.getEntityReference();
    LOG.debug("Created reviewer user 1: {}", reviewer1.getName());

    CreateUser createReviewer2 =
        new CreateUser()
            .withName("testReviewer2_" + suffix)
            .withEmail("testReviewer2_" + suffix + "@example.com")
            .withDisplayName("Test Reviewer 2");
    User reviewer2 = client.users().create(createReviewer2);
    EntityReference reviewer2Ref = reviewer2.getEntityReference();
    LOG.debug("Created reviewer user 2: {}", reviewer2.getName());

    // Create an approval workflow for tags (which support reviewers)
    String approvalWorkflowJson =
        """
            {
              "name": "%s",
              "displayName": "Tag Approval Workflow",
              "description": "Workflow for testing reviewer change functionality",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["tag"],
                  "events": ["Created", "Updated"],
                  "exclude": ["reviewers"],
                  "filter": %s
                },
                "output": ["relatedEntity", "updatedBy"]
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "ApproveTag",
                  "displayName": "Approve Tag",
                  "type": "userTask",
                  "subType": "userApprovalTask",
                  "config": {
                    "assignees": {
                      "addReviewers": true,
                      "addOwners": false,
                      "candidates": []
                    },
                    "approvalThreshold": 1,
                    "rejectionThreshold": 1
                  },
                  "input": ["relatedEntity"],
                  "inputNamespaceMap": {
                    "relatedEntity": "global"
                  },
                  "output": ["updatedBy"],
                  "branches": ["true", "false"]
                },
                {
                  "name": "end",
                  "displayName": "End",
                  "type": "endEvent",
                  "subType": "endEvent"
                }
              ],
              "edges": [
                {
                  "from": "start",
                  "to": "ApproveTag"
                },
                {
                  "from": "ApproveTag",
                  "to": "end",
                  "condition": "approve"
                },
                {
                  "from": "ApproveTag",
                  "to": "end",
                  "condition": "reject"
                }
              ],
              "config": {
                "storeStageStatus": true
              }
            }
            """;

    CreateWorkflowDefinition approvalWorkflow =
        JsonUtils.readValue(
            approvalWorkflowJson.formatted(
                "wf_tagApprovalWorkflow_" + suffix,
                // Only this test's tags start a run: the class runs next to other tests.
                ownEntitiesFilterJson("tag", "WorkflowApprovalTestClassification_" + suffix)),
            CreateWorkflowDefinition.class);

    // Create the approval workflow
    WorkflowDefinition createdWorkflow = client.workflowDefinitions().create(approvalWorkflow);
    assertNotNull(createdWorkflow);
    trackWorkflow(createdWorkflow.getName(), createdWorkflow.getId().toString());
    LOG.debug("Created tag approval workflow: {}", createdWorkflow.getName());
    waitForWorkflowDeployment(client, createdWorkflow.getName());

    // Create a classification for our test tags
    // Classification CreateClassification doesn't follow usual pattern? Checking Service...
    // Client.classifications().create(CreateClassification)
    CreateClassification createClassification =
        new CreateClassification()
            .withName("WorkflowApprovalTestClassification_" + suffix)
            .withDescription("Test classification for workflow");

    Classification classification = client.classifications().create(createClassification);
    LOG.debug("Created classification: {}", classification.getName());

    // Create a tag with initial reviewer - simple test with reviewer1 first
    CreateTag createTag =
        new CreateTag()
            .withName("TestTag")
            .withClassification(classification.getName())
            .withDescription("Test Tag")
            .withReviewers(List.of(reviewer1Ref));

    // Create the tag with ADMIN (not a reviewer) so it triggers approval workflow
    Tag tag = client.tags().create(createTag);
    assertNotNull(tag.getEntityStatus(), "Tag should have an entity status");
    assertEquals(1, tag.getReviewers().size(), "Tag should have 1 reviewer");
    assertEquals(
        reviewer1.getId(),
        tag.getReviewers().getFirst().getId(),
        "reviewer1 should be the reviewer");
    LOG.debug("Created tag with reviewer1: {}, Status: {}", tag.getName(), tag.getEntityStatus());

    // Verify that an approval task was created and assigned to the reviewers
    Task approvalTask =
        awaitOpenApprovalTaskAssignedTo(client, tag.getFullyQualifiedName(), reviewer1.getId());
    assertEquals(TaskEntityStatus.Open, approvalTask.getStatus(), "Task should be open");

    // Verify initial assignee is reviewer1
    List<EntityReference> assignees = approvalTask.getAssignees();
    assertNotNull(assignees, "Assignees should not be null");
    assertFalse(assignees.isEmpty(), "Task should have at least 1 assignee");
    assertTrue(
        assignees.stream().anyMatch(a -> a.getId().equals(reviewer1.getId())),
        "reviewer1 should be an assignee");
    LOG.debug("Initial task assignee verified: reviewer1");

    // Now update the tag's reviewers - simple change from reviewer1 to reviewer2
    // Create a JSON Patch to update reviewers
    Tag originalTag = client.tags().get(tag.getId());
    Tag updatedTagObj = JsonUtils.deepCopy(originalTag, Tag.class);
    updatedTagObj.setReviewers(List.of(reviewer2Ref));

    // client patch expects JsonNode
    Tag updatedTag =
        client
            .tags()
            .patch(
                tag.getId(),
                JsonUtils.readTree(JsonUtils.getJsonPatch(originalTag, updatedTagObj).toString()));

    assertEquals(1, updatedTag.getReviewers().size(), "Updated tag should have 1 reviewer");
    assertEquals(
        reviewer2.getId(),
        updatedTag.getReviewers().getFirst().getId(),
        "reviewer2 should now be the reviewer");
    LOG.debug("Tag reviewer changed from reviewer1 to reviewer2");

    // With "reviewers" excluded the change does not start the workflow again, so the open approval
    // step follows the entity: the same task is now asked of the new reviewer
    // (ADR:2026-12-09-derived-task-assignees-follow-the-entity).
    final UUID taskId = approvalTask.getId();
    await("task " + taskId + " follows the reviewer change")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              Task task = openApprovalTaskById(tag.getFullyQualifiedName(), taskId);
              assertNotNull(task, "The approval task should still be open");
              assertEquals(taskId, task.getId(), "The reviewer change must not supersede the task");
              assertEquals(
                  Set.of(reviewer2.getId()),
                  assigneeIds(task),
                  "the open task is asked of the new reviewer only");
            });

    LOG.info("test_reviewerChangeMovesApprovalTaskToTheNewReviewer completed successfully");
  }

  /**
   * A stop request lands on an EXCEPTION instance whose process still runs, as a failed job attempt
   * that Flowable retries leaves it, and is refused once the process itself ended with EXCEPTION,
   * so terminate cannot answer 202 for a stop nothing would apply.
   */
  @Test
  void test_terminateStopRequestIsRefusedOnceTheProcessEnded(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("stopAfterEnd");
    trackWorkflowFromJson(
        MAPPER.readTree(
            executeWorkflowRequest(
                client, HttpMethod.POST, BASE_PATH, buildMinimalWorkflowRequest(workflowName))));
    WorkflowInstanceRepository instances =
        (WorkflowInstanceRepository) Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE);
    long now = System.currentTimeMillis();
    Map<String, Object> sinkException =
        Map.of(
            WorkflowVariableHandler.getNamespacedVariableName(
                Workflow.GLOBAL_NAMESPACE, Workflow.EXCEPTION_VARIABLE),
            "sink exploded");
    StopRequest stopRequest = new StopRequest(true, "Terminated by admin: it", "admin", now);
    UUID endedId = UUID.randomUUID();
    UUID retriedId = UUID.randomUUID();
    instances.addNewWorkflowInstance(workflowName, endedId, now, Map.of());
    instances.addNewWorkflowInstance(workflowName, retriedId, now, Map.of());

    instances.recordProcessEnd(endedId, now, sinkException);
    instances.updateWorkflowInstance(retriedId, now, sinkException);

    assertFalse(instances.requestStop(endedId, stopRequest), "the process already ended");
    assertEquals(WorkflowInstance.WorkflowStatus.EXCEPTION, instances.getById(endedId).getStatus());
    assertTrue(instances.findStopRequest(endedId).isEmpty());
    assertTrue(instances.requestStop(retriedId, stopRequest), "the failed job is still retried");
    instances.recordProcessEnd(retriedId, now, Map.of());
    WorkflowInstance stopped = instances.getById(retriedId);
    assertEquals(WorkflowInstance.WorkflowStatus.FAILURE, stopped.getStatus());
    assertEquals(stopRequest.reason(), stopped.getException());
  }

  @Test
  void test_upsertOfGatedFieldIsHeldForApproval(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String published = "published term description";
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("upsertGate"))
                    .withDescription("glossary")
                    .withReviewers(List.of(user1().ref())));
    GlossaryTerm term =
        client
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("upsertTerm")
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription(published));
    // The term has a reviewer the creator is not, so the seeded glossary approval workflow moves
    // it to In Review asynchronously. An upsert staged before that write lands is refused as a
    // concurrent change; the term is quiet once it waits on that review.
    awaitGlossaryTermStatus(client, term, EntityStatus.IN_REVIEW);

    final Task statusReview = awaitOwnApprovalTask(client, term);
    String hookWorkflowId =
        deployHookWorkflow(
            client, "glossaryTerm", term.getFullyQualifiedName(), List.of("description"));

    // An upsert body carries no id; the stored term must be matched as the same asset.
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/glossaryTerms",
            new CreateGlossaryTerm()
                .withName(term.getName())
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("proposed via upsert"),
            RequestOptions.builder().build());

    // The seeded review also has a task for USER1, so only the gate's own task proves the hold.
    Task gateTask =
        awaitOpenApprovalTaskOf(
            client, term.getFullyQualifiedName(), UUID.fromString(hookWorkflowId));
    assertTrue(assigneeIds(gateTask).contains(user1().id()));
    assertEquals(
        published, client.glossaryTerms().get(term.getId().toString(), "").getDescription());
    JsonNode request = onlyChangeRequest(client, term.getId());
    assertEquals("Pending", request.get("status").asText());
    assertEquals("admin", request.get("requestedBy").asText());

    approve(statusReview);
    awaitGlossaryTermStatus(client, term, EntityStatus.APPROVED);
    assertEquals(
        TaskEntityStatus.Approved, client.tasks().get(statusReview.getId().toString()).getStatus());
    assertEquals(
        TaskEntityStatus.Open, client.tasks().get(gateTask.getId().toString()).getStatus());
    assertEquals("Pending", changeRequest(request.get("id").asText()).get("status").asText());
    assertEquals(published, termById(term).getDescription());
  }

  private String deployHookWorkflow(
      OpenMetadataClient client, String entityType, String entityFqn, List<String> include)
      throws Exception {
    return deployHookWorkflow(client, entityType, entityFqn, include, List.of(), null);
  }

  private String deployHookWorkflow(
      OpenMetadataClient client,
      String entityType,
      String entityFqn,
      List<String> include,
      List<String> exclude,
      String extraExclusion)
      throws Exception {
    String workflowName = "hookGate" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                hookWorkflowJson(
                    workflowName, entityType, entityFqn, include, exclude, extraExclusion));
    return createWorkflow(client, workflowName, workflow);
  }
}
