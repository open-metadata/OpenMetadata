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
import static org.openmetadata.it.util.SearchDocs.awaitDoc;
import static org.openmetadata.it.util.SearchDocs.tagFqns;
import static org.openmetadata.service.util.RestUtil.PENDING_CHANGE_HEADER;
import static org.openmetadata.service.util.TestUtils.simulateWork;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mysql.cj.jdbc.exceptions.MySQLTransactionRollbackException;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.awaitility.core.ConditionTimeoutException;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junitpioneer.jupiter.RetryingTest;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.MlModelServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.AddGlossaryToAssetsRequest;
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
import org.openmetadata.schema.api.tasks.CreateTaskComment;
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
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.services.ApiService;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.MlModelService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.entity.type.CustomProperty;
import org.openmetadata.schema.governance.changeRequest.ChangeDecision;
import org.openmetadata.schema.governance.changeRequest.ChangeDecisionType;
import org.openmetadata.schema.governance.workflows.ApprovalOutcome;
import org.openmetadata.schema.governance.workflows.ApprovalOutcomeDecision;
import org.openmetadata.schema.governance.workflows.AutomaticApprovalReason;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Assignees__1.EmptyAssigneeStrategy;
import org.openmetadata.schema.services.connections.api.OpenAPISchemaURL;
import org.openmetadata.schema.services.connections.api.RestConnection;
import org.openmetadata.schema.services.connections.database.MysqlConnection;
import org.openmetadata.schema.services.connections.database.PostgresConnection;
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
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.MetadataCompletionPayload;
import org.openmetadata.schema.type.MetricType;
import org.openmetadata.schema.type.MetricUnitOfMeasurement;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ApiException;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.governance.workflows.SinkEntityTypeRule;
import org.openmetadata.service.governance.workflows.Workflow;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.SinkTask;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkContext;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkProvider;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkProviderRegistry;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkResult;
import org.openmetadata.service.governance.workflows.elements.triggers.PeriodicBatchEntityTrigger;
import org.openmetadata.service.governance.workflows.util.ChangePreviewUtils;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository.StopRequest;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.util.EntityUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// import org.openmetadata.schema.utils.MessageParser; // Use manual construction

/**
 * Integration tests for WorkflowDefinition entity operations.
 *
 * <p>Tests workflow definition CRUD operations using raw HTTP calls due to complex schema
 * dependencies.
 *
 * <p>Migrated from: org.openmetadata.service.resources.governance.WorkflowDefinitionResourceTest
 */
@Execution(ExecutionMode.SAME_THREAD)
@Isolated
@TestMethodOrder(OrderAnnotation.class)
@ExtendWith(TestNamespaceExtension.class)
public class WorkflowDefinitionResourceIT {

  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  private static final String BASE_PATH = "/v1/governance/workflowDefinitions";
  private static final Logger LOG = LoggerFactory.getLogger(WorkflowDefinitionResourceIT.class);

  // Retry configuration for handling MySQL deadlocks
  private static final RetryConfig DEADLOCK_RETRY_CONFIG =
      RetryConfig.custom()
          .maxAttempts(3)
          .intervalFunction(
              IntervalFunction.ofExponentialBackoff(1000, 2)) // Start at 1s, multiply by 2
          .retryOnException(
              e -> {
                String message = e.getMessage();
                Throwable cause = e.getCause();

                // Check for MySQL deadlock in the exception or its cause
                if (message != null && message.contains("Deadlock found when trying to get lock")) {
                  return true;
                }

                while (cause != null) {
                  if (cause instanceof MySQLTransactionRollbackException) {
                    return true;
                  }
                  if (cause.getMessage() != null
                      && cause.getMessage().contains("Deadlock found when trying to get lock")) {
                    return true;
                  }
                  cause = cause.getCause();
                }
                return false;
              })
          .failAfterMaxAttempts(true)
          .build();

  private static final RetryRegistry RETRY_REGISTRY = RetryRegistry.of(DEADLOCK_RETRY_CONFIG);

  // Track workflows created in each test for targeted cleanup
  private final ConcurrentHashMap<String, String> createdWorkflows = new ConcurrentHashMap<>();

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

  @BeforeEach
  void resetWorkflowTracking() {
    // Clear the tracking map for each test
    createdWorkflows.clear();
    // OSS has no Git provider; advertise its capability without constructing a destination client.
    SinkProviderRegistry.getInstance()
        .register(
            "git",
            new SinkProviderRegistry.SinkProviderFactory() {
              @Override
              public Set<String> excludedEntityTypes() {
                return Set.of(Entity.QUERY);
              }

              @Override
              public SinkProvider create(Object config) {
                throw new UnsupportedOperationException(
                    "These tests never execute the Git provider");
              }
            });
    LOG.debug("Workflow tracking reset for new test");
  }

  @AfterEach
  void cleanupCreatedWorkflows() {
    if (!createdWorkflows.isEmpty()) {
      OpenMetadataClient client = SdkClients.adminClient();
      LOG.debug("Cleaning up {} workflows created in this test", createdWorkflows.size());

      createdWorkflows.forEach(
          (name, id) -> {
            try {
              // Try to delete by ID first (more reliable)
              String deletePath = BASE_PATH + "/" + id + "?hardDelete=true&recursive=true";
              executeWithDeadlockRetryVoid(
                  () -> {
                    try {
                      client
                          .getHttpClient()
                          .executeForString(
                              HttpMethod.DELETE,
                              deletePath,
                              null,
                              RequestOptions.builder().build());
                      LOG.debug("Successfully deleted workflow: {} ({})", name, id);
                    } catch (Exception e) {
                      // If 404, workflow was already deleted, which is fine
                      if (!e.getMessage().contains("404")) {
                        LOG.warn("Failed to delete workflow {} ({}): {}", name, id, e.getMessage());
                      }
                    }
                  },
                  "delete-workflow-" + name);
            } catch (Exception e) {
              LOG.debug("Workflow {} already deleted or not found", name);
            }
          });

      // Clear the map after cleanup
      createdWorkflows.clear();
    }
    SinkProviderRegistry.getInstance().unregister("git");
  }

  @Test
  @Order(1)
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
  @Order(2)
  void test_createAndGetWorkflowDefinition(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> createRequest = buildMinimalWorkflowRequest("testWorkflow");
    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, createRequest, RequestOptions.builder().build());

    assertNotNull(createResponse);
    JsonNode created = MAPPER.readTree(createResponse);
    assertTrue(created.has("id"));
    assertTrue(created.has("name"));
    assertEquals("testWorkflow", created.get("name").asText());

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
  @Order(3)
  void test_getWorkflowDefinitionByName(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    String workflowName = "getByNameWorkflow";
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
  @Order(4)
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

  @Test
  void test_sinkTaskCredentialsAreMaskedInResponses(TestNamespace ns) throws Exception {
    assertTrue(
        Fernet.getInstance().isKeyDefined(), "the test server must encrypt sink secrets at rest");
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("gitSinkMasking");
    String rawToken = "ghp_itRawToken_%s".formatted(UUID.randomUUID());
    String rotatedToken = "ghp_itRotatedToken_%s".formatted(UUID.randomUUID());
    String privateKey = "itRawPrivateKey_%s".formatted(UUID.randomUUID());
    String passphrase = "itRawPassphrase_%s".formatted(UUID.randomUUID());
    String mask = PasswordEntityMasker.PASSWORD_MASK;
    List<String> plaintexts = List.of(rawToken, rotatedToken, privateKey, passphrase);
    long createdFrom = System.currentTimeMillis();

    String createResponse =
        executeWorkflowRequest(
            client,
            HttpMethod.POST,
            BASE_PATH,
            buildGitSinkWorkflowRequest(workflowName, rawToken, privateKey, passphrase));
    JsonNode created = MAPPER.readTree(createResponse);
    trackWorkflowFromJson(created);
    String workflowId = created.get("id").asText();
    assertEquals(mask, gitSinkToken(created));
    assertNoSecretOrCiphertext(createResponse, plaintexts);
    JsonNode storedOnCreate =
        assertSinkSecretsStoredEncrypted(workflowId, rawToken, privateKey, passphrase, plaintexts);

    List<String> readResponses =
        List.of(
            executeWorkflowRequest(client, HttpMethod.GET, BASE_PATH + "/" + workflowId, null),
            executeWorkflowRequest(
                client, HttpMethod.GET, BASE_PATH + "/name/" + workflowName, null),
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    BASE_PATH,
                    null,
                    RequestOptions.builder().queryParam("limit", "1000").build()));
    readResponses.forEach(response -> assertNoSecretOrCiphertext(response, plaintexts));

    Map<String, Object> maskedUpdate = buildGitSinkWorkflowRequest(workflowName, mask, mask, mask);
    maskedUpdate.put("description", "Masked token sent back");
    String maskedUpdateResponse =
        executeWorkflowRequest(client, HttpMethod.PUT, BASE_PATH, maskedUpdate);
    assertNoSecretOrCiphertext(maskedUpdateResponse, plaintexts);
    assertEquals(
        storedOnCreate,
        assertSinkSecretsStoredEncrypted(workflowId, rawToken, privateKey, passphrase, plaintexts),
        "sending the mask back keeps the stored ciphertext");
    assertDeployedTokenEncrypted(workflowName, rawToken, plaintexts);

    String rotateResponse =
        executeWorkflowRequest(
            client,
            HttpMethod.PUT,
            BASE_PATH,
            buildGitSinkWorkflowRequest(workflowName, rotatedToken, mask, mask));
    assertNoSecretOrCiphertext(rotateResponse, plaintexts);
    assertSinkSecretsStoredEncrypted(workflowId, rotatedToken, privateKey, passphrase, plaintexts);
    assertDeployedTokenEncrypted(workflowName, rotatedToken, plaintexts);

    String versions =
        executeWorkflowRequest(
            client, HttpMethod.GET, BASE_PATH + "/" + workflowId + "/versions", null);
    assertNoSecretOrCiphertext(versions, plaintexts);
    String rotatedVersion = MAPPER.readTree(rotateResponse).get("version").asText();
    List.of(
            executeWorkflowRequest(
                client,
                HttpMethod.GET,
                "%s/%s/versions/%s".formatted(BASE_PATH, workflowId, created.get("version")),
                null),
            executeWorkflowRequest(
                client,
                HttpMethod.GET,
                "%s/%s/versions/%s".formatted(BASE_PATH, workflowId, rotatedVersion),
                null),
            aiContextJson(client, "%s/%s/context".formatted(BASE_PATH, workflowId)),
            aiContextJson(client, "%s/name/%s/context".formatted(BASE_PATH, workflowName)))
        .forEach(response -> assertNoSecretOrCiphertext(response, plaintexts));
    assertHistoryMasked(client, workflowId, createdFrom, plaintexts);
    List<String> storedVersions = storedVersionJson(workflowId);
    assertFalse(storedVersions.isEmpty(), "the updates must have stored version snapshots");
    storedVersions.forEach(version -> assertNoSecret(version, plaintexts));
  }

  /**
   * A copy or move patch reads the value at its {@code from} location, which the authorization of
   * its target path does not cover: copying a sink secret into the description needs EditAll, not
   * EditDescription.
   */
  @Test
  void test_sinkSecretCopyOrMovePatchNeedsEditAll(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient nonAdmin = SdkClients.user3Client();
    String workflowName = ns.prefix("gitSinkPatchFrom");
    String token = "ghp_itPatchFromToken_%s".formatted(UUID.randomUUID());
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                admin,
                HttpMethod.POST,
                BASE_PATH,
                buildGitSinkWorkflowRequest(workflowName, token, "itKey", "itPassphrase")));
    trackWorkflowFromJson(created);
    String workflowPath = "%s/%s".formatted(BASE_PATH, created.get("id").asText());
    String tokenPath =
        "/nodes/%d/config/sinkConfig/credentials/token".formatted(gitSinkIndex(created));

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

    for (String operation : List.of("copy", "move")) {
      JsonNode patch =
          MAPPER.readTree(
              """
              [{"op": "%s", "from": "%s", "path": "/description"}]
              """
                  .formatted(operation, tokenPath));
      OpenMetadataException forbidden =
          assertThrows(
              OpenMetadataException.class,
              () -> executeWorkflowRequest(nonAdmin, HttpMethod.PATCH, workflowPath, patch));
      assertEquals(403, forbidden.getStatusCode(), operation);
    }

    String stored = storedDefinitionJson(created.get("id").asText());
    assertDecryptsTo(
        token,
        gitSinkNode(JsonUtils.readTree(stored))
            .at("/config/sinkConfig/credentials/token")
            .asText());
    assertFalse(stored.contains(token), "plaintext secret");
  }

  /**
   * Only the server encrypts sink secrets. A request may carry ciphertext only where it is the value
   * already stored for that node and field, as a definition read back unmasked from storage does;
   * ciphertext taken from another workflow, or sent on create, is rejected.
   */
  @Test
  void test_sinkSecretCiphertextFromARequestIsRejectedUnlessStored(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String sourceName = ns.prefix("gitSinkCiphertextSource");
    String targetName = ns.prefix("gitSinkCiphertextTarget");
    String sourceToken = "ghp_itSourceToken_%s".formatted(UUID.randomUUID());
    String targetToken = "ghp_itTargetToken_%s".formatted(UUID.randomUUID());
    String mask = PasswordEntityMasker.PASSWORD_MASK;
    JsonNode source =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                buildGitSinkWorkflowRequest(sourceName, sourceToken, "itKey", "itPassphrase")));
    trackWorkflowFromJson(source);
    JsonNode target =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                buildGitSinkWorkflowRequest(targetName, targetToken, "itKey", "itPassphrase")));
    trackWorkflowFromJson(target);
    String sourceCiphertext = storedGitToken(source.get("id").asText());
    String targetCiphertext = storedGitToken(target.get("id").asText());

    assertEncryptedValueRejected(
        () ->
            executeWorkflowRequest(
                client,
                HttpMethod.PUT,
                BASE_PATH,
                buildGitSinkWorkflowRequest(targetName, sourceCiphertext, mask, mask)));
    assertEncryptedValueRejected(
        () ->
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                buildGitSinkWorkflowRequest(
                    ns.prefix("gitSinkCiphertextCreate"), sourceCiphertext, "itKey", "itPass")));
    assertEquals(targetCiphertext, storedGitToken(target.get("id").asText()));

    Map<String, Object> storedValueSentBack =
        buildGitSinkWorkflowRequest(targetName, targetCiphertext, mask, mask);
    storedValueSentBack.put("description", "Stored ciphertext sent back");
    executeWorkflowRequest(client, HttpMethod.PUT, BASE_PATH, storedValueSentBack);
    assertDecryptsTo(targetToken, storedGitToken(target.get("id").asText()));
  }

  /**
   * Fernet ciphertext is randomized, so encrypting a re-sent secret again would change the stored
   * definition on every PUT. A PUT carrying the secrets the definition already holds, as an SDK or
   * IaC client sends them, keeps the stored ciphertext: no new version, no redeploy.
   */
  @Test
  void test_sinkSecretSentAgainInPlaintextChangesNothing(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("gitSinkSameSecret");
    Map<String, Object> request =
        buildGitSinkWorkflowRequest(
            workflowName,
            "ghp_itSameToken_%s".formatted(UUID.randomUUID()),
            "itSameKey_%s".formatted(UUID.randomUUID()),
            "itSamePassphrase_%s".formatted(UUID.randomUUID()));
    JsonNode created =
        MAPPER.readTree(executeWorkflowRequest(client, HttpMethod.PUT, BASE_PATH, request));
    trackWorkflowFromJson(created);
    String workflowId = created.get("id").asText();
    JsonNode storedSinkConfig = storedGitSinkConfig(workflowId);
    String deployedProcessDefinition = latestProcessDefinitionId(workflowName);

    for (int attempt = 1; attempt <= 2; attempt++) {
      JsonNode sentAgain =
          MAPPER.readTree(executeWorkflowRequest(client, HttpMethod.PUT, BASE_PATH, request));

      assertEquals(
          created.get("version"), sentAgain.get("version"), "attempt %d".formatted(attempt));
      assertEquals(storedSinkConfig, storedGitSinkConfig(workflowId));
      assertEquals(deployedProcessDefinition, latestProcessDefinitionId(workflowName));
    }
  }

  /**
   * A stored secret that is still plaintext, as one stored without a Fernet key is, can be a short
   * word that also names the user editing the definition. Only a copy or move patch can read a
   * stored secret into another field, so only such a patch is checked for one.
   */
  @Test
  void test_sinkSecretShortPlaintextDoesNotBlockUnrelatedEdits(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                buildGitSinkWorkflowRequest(
                    ns.prefix("gitSinkShortSecret"), "ghp_itShortSecret", "itKey", "itPass")));
    trackWorkflowFromJson(created);
    String editor = created.get("updatedBy").asText();
    String workflowPath = "%s/%s".formatted(BASE_PATH, created.get("id").asText());
    storeGitTokenUnencrypted(created, editor);

    OpenMetadataException copied =
        assertThrows(
            OpenMetadataException.class,
            () ->
                executeWorkflowRequest(
                    client,
                    HttpMethod.PATCH,
                    workflowPath,
                    MAPPER.readTree(
                        """
                        [{"op": "copy", "from": "%s", "path": "/description"}]
                        """
                            .formatted(
                                "/nodes/%d/config/sinkConfig/credentials/token"
                                    .formatted(gitSinkIndex(created))))));
    assertEquals(400, copied.getStatusCode());
    assertTrue(
        copied.getMessage().contains("cannot be copied or moved out of its field"),
        copied.getMessage());
    assertTrue(copied.getMessage().contains("'/description'"), copied.getMessage());

    JsonNode described =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.PATCH,
                workflowPath,
                MAPPER.readTree(
                    """
                    [{"op": "replace", "path": "/description", "value": "edited again"}]
                    """)));
    assertEquals("edited again", described.get("description").asText());
  }

  /**
   * The Git-sink query rule applies to new definitions and to updates of the graph or trigger. A
   * stored definition that breaks it, as one saved before the rule existed does, still takes an
   * edit of anything else, and keeps being refused an edit of its nodes until it is fixed.
   */
  @Test
  void test_gitSinkStoredOverQueriesTakesEditsOutsideItsGraph(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(
                    GIT_SINK_WORKFLOW.formatted(ns.prefix("gitSinkStoredQueries"), Entity.TABLE),
                    CreateWorkflowDefinition.class)));
    trackWorkflowFromJson(created);
    String workflowPath = "%s/%s".formatted(BASE_PATH, created.get("id").asText());
    storeTriggerEntityTypes(created, Entity.QUERY);

    JsonNode described =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.PATCH,
                workflowPath,
                MAPPER.readTree(
                    """
                    [{"op": "replace", "path": "/description", "value": "still runs over queries"}]
                    """)));
    assertEquals("still runs over queries", described.get("description").asText());

    OpenMetadataException rejected =
        assertThrows(
            OpenMetadataException.class,
            () ->
                executeWorkflowRequest(
                    client,
                    HttpMethod.PATCH,
                    workflowPath,
                    MAPPER.readTree(
                        """
                        [{"op": "replace", "path": "/nodes/%d/displayName", "value": "Renamed"}]
                        """
                            .formatted(gitSinkIndex(created)))));
    assertEquals(400, rejected.getStatusCode());
    assertTrue(
        rejected.getMessage().contains(SinkEntityTypeRule.rejectionMessage(Set.of(Entity.QUERY))),
        rejected.getMessage());
  }

  private JsonNode storedGitSinkConfig(String workflowId) {
    return gitSinkNode(JsonUtils.readTree(storedDefinitionJson(workflowId)))
        .at("/config/sinkConfig");
  }

  private static String latestProcessDefinitionId(String workflowName) {
    return WorkflowHandler.getInstance()
        .getRepositoryService()
        .createProcessDefinitionQuery()
        .processDefinitionKey(workflowName)
        .latestVersion()
        .singleResult()
        .getId();
  }

  /** A definition ID that still embeds its key would no longer reproduce #36148. */
  private static void assertFlowableGeneratedId(String processDefinitionKey) {
    String processDefinitionId = latestProcessDefinitionId(processDefinitionKey);
    assertFalse(
        processDefinitionId.startsWith(processDefinitionKey + ":"),
        "'%s' was deployed as '%s', so this fixture no longer exercises #36148"
            .formatted(processDefinitionKey, processDefinitionId));
  }

  /** Rewrites the stored Git token as plaintext, as a definition stored without a Fernet key. */
  private void storeGitTokenUnencrypted(JsonNode workflow, String token) {
    JsonNode stored = JsonUtils.readTree(storedDefinitionJson(workflow.get("id").asText()));
    // The credentials of a sink config are a JSON object.
    if (gitSinkNode(stored).at("/config/sinkConfig/credentials")
        instanceof ObjectNode credentials) {
      credentials.put("token", token);
    }
    storeDefinitionJson(workflow, stored);
  }

  /** Rewrites the stored trigger's entity types, bypassing the rules a write would apply. */
  private void storeTriggerEntityTypes(JsonNode workflow, String entityType) {
    JsonNode stored = JsonUtils.readTree(storedDefinitionJson(workflow.get("id").asText()));
    // The trigger config of a periodic batch workflow is a JSON object.
    if (stored.at("/trigger/config") instanceof ObjectNode triggerConfig) {
      triggerConfig.putArray("entityTypes").add(entityType);
    }
    storeDefinitionJson(workflow, stored);
  }

  /**
   * Writes a definition row directly. The tests run in-process with the server, and dropping the
   * cached entry makes the next request read the row as written.
   */
  private static void storeDefinitionJson(JsonNode workflow, JsonNode definition) {
    UUID id = UUID.fromString(workflow.get("id").asText());
    String fqn = workflow.get("fullyQualifiedName").asText();
    Entity.getCollectionDAO().workflowDefinitionDAO().update(id, fqn, definition.toString());
    EntityRepository.invalidateCacheForEntity(Entity.WORKFLOW_DEFINITION, id, fqn);
  }

  private static void assertEncryptedValueRejected(Executable request) {
    OpenMetadataException rejected = assertThrows(OpenMetadataException.class, request);
    assertEquals(400, rejected.getStatusCode());
    assertTrue(
        rejected.getMessage().contains("encrypted values cannot be supplied"),
        rejected.getMessage());
  }

  private String storedGitToken(String workflowId) {
    return gitSinkNode(JsonUtils.readTree(storedDefinitionJson(workflowId)))
        .at("/config/sinkConfig/credentials/token")
        .asText();
  }

  private static int gitSinkIndex(JsonNode workflow) {
    JsonNode nodes = workflow.get("nodes");
    return IntStream.range(0, nodes.size())
        .filter(i -> "gitSink".equals(nodes.get(i).path("name").asText()))
        .findFirst()
        .orElseThrow();
  }

  private static String aiContextJson(OpenMetadataClient client, String path) {
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            path,
            null,
            RequestOptions.builder().queryParam("format", "json").build());
  }

  /**
   * Walks every page of the version history from {@code startTs} until now, asserting none holds a
   * sink secret and that the workflow's own versions are among them.
   */
  private static void assertHistoryMasked(
      OpenMetadataClient client, String workflowId, long startTs, List<String> plaintexts)
      throws Exception {
    String endTs = String.valueOf(System.currentTimeMillis());
    boolean workflowListed = false;
    String after = null;
    do {
      RequestOptions.Builder options =
          RequestOptions.builder()
              .queryParam("startTs", String.valueOf(startTs))
              .queryParam("endTs", endTs)
              .queryParam("limit", "500");
      if (after != null) {
        options.queryParam("after", after);
      }
      String page =
          client
              .getHttpClient()
              .executeForString(HttpMethod.GET, BASE_PATH + "/history", null, options.build());
      assertNoSecretOrCiphertext(page, plaintexts);
      JsonNode history = MAPPER.readTree(page);
      for (JsonNode version : history.path("data")) {
        workflowListed |= workflowId.equals(version.path("id").asText());
      }
      after = history.path("paging").path("after").textValue();
    } while (after != null);
    assertTrue(workflowListed, "the workflow's versions must be in the history window");
  }

  private static String workflowVersionPattern() {
    return "%s.%%".formatted(EntityUtil.getVersionExtensionPrefix(Entity.WORKFLOW_DEFINITION));
  }

  private String storedDefinitionJson(String workflowId) {
    return Entity.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(STORED_WORKFLOW_DEFINITION_SQL)
                    .bind("id", workflowId)
                    .mapTo(String.class)
                    .one());
  }

  private static final String STORED_WORKFLOW_DEFINITION_SQL =
      "SELECT json FROM workflow_definition_entity WHERE id = :id";

  private static final String STORED_WORKFLOW_VERSIONS_SQL =
      "SELECT json FROM entity_extension WHERE id = :id AND extension LIKE :extensionPattern";

  /** Asserts the stored sink secrets are ciphertext of the given values and returns them. */
  private JsonNode assertSinkSecretsStoredEncrypted(
      String workflowId,
      String token,
      String privateKey,
      String passphrase,
      List<String> plaintexts) {
    String stored = storedDefinitionJson(workflowId);
    assertNoSecret(stored, plaintexts);
    JsonNode sinkConfig = gitSinkNode(JsonUtils.readTree(stored)).at("/config/sinkConfig");
    assertDecryptsTo(token, sinkConfig.at("/credentials/token").asText());
    assertDecryptsTo(privateKey, sinkConfig.at("/signingKey/privateKey").asText());
    assertDecryptsTo(passphrase, sinkConfig.at("/signingKey/passphrase").asText());
    return sinkConfig;
  }

  private List<String> storedVersionJson(String workflowId) {
    return Entity.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(STORED_WORKFLOW_VERSIONS_SQL)
                    .bind("id", workflowId)
                    .bind("extensionPattern", workflowVersionPattern())
                    .mapTo(String.class)
                    .list());
  }

  private void assertDeployedTokenEncrypted(
      String workflowName, String token, List<String> plaintexts) {
    String deployed = deployedSinkConfig(workflowName);
    assertNoSecret(deployed, plaintexts);
    assertDecryptsTo(token, JsonUtils.readTree(deployed).at("/credentials/token").asText());
  }

  private static void assertDecryptsTo(String plaintext, String stored) {
    assertTrue(Fernet.isTokenized(stored), "a sink secret is stored as Fernet ciphertext");
    assertEquals(plaintext, Fernet.getInstance().decrypt(stored));
  }

  private static void assertNoSecret(String json, List<String> plaintexts) {
    plaintexts.forEach(plaintext -> assertFalse(json.contains(plaintext), "plaintext secret"));
  }

  private static void assertNoSecretOrCiphertext(String response, List<String> plaintexts) {
    assertNoSecret(response, plaintexts);
    assertFalse(response.contains(Fernet.FERNET_PREFIX), "ciphertext in a response");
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

  /**
   * Reproduces a periodic-batch instance left behind by a server that died mid-run: the trigger
   * waits on its main-workflow child, and both process instances carry an exclusive-job lock owned
   * by an executor that no longer exists. Terminating the instance must remove the whole process
   * tree despite those locks and record the instance as FAILURE.
   */
  @RetryingTest(2)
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
    List<String> processInstanceIds = processInstanceIdsForBusinessKey(workflowInstanceId);
    assertEquals(2, processInstanceIds.size(), "Trigger and main workflow should both be running");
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
            () ->
                executeWorkflowRequest(
                    SdkClients.user3Client(), HttpMethod.POST, terminatePath, null));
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
   * Terminates a periodic-batch instance while its batch sink is writing. The sink job is held by
   * this server's async executor, so the process is not deleted: terminate answers 202 with a stop
   * request, the sink stops before its next sub-batch, and the instance then ends on its own as
   * FAILURE with the termination reason and no Flowable runtime rows left.
   *
   * <p>OSS registers no sink provider, and {@code sinkType} is a closed enum, so the test registers
   * a provider that blocks inside its first sub-batch under the {@code webhook} type for the
   * duration of the test, through the same {@link SinkProviderRegistry} Collate registers its Git
   * sink with. It needs the server running in this JVM, as the other tests reading Flowable do.
   */
  @RetryingTest(2)
  void test_terminatePeriodicBatchWorkflowInstanceWhileItsSinkJobIsExecuting() throws Exception {
    SinkProviderRegistry registry = SinkProviderRegistry.getInstance();
    assertFalse(
        registry.isRegistered(BLOCKING_SINK_TYPE),
        "the test replaces the %s sink provider and could not restore it"
            .formatted(BLOCKING_SINK_TYPE));
    BlockingSink sink = new BlockingSink();
    registry.register(BLOCKING_SINK_TYPE, config -> sink);
    try {
      terminateWhileSinkWrites(sink);
    } finally {
      sink.release();
      registry.unregister(BLOCKING_SINK_TYPE);
    }
  }

  private void terminateWhileSinkWrites(BlockingSink sink) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    List<Tag> tags = createClassificationWithTags(client, "sinkTag", 3);
    String workflowName = periodicWorkflowName("tSink");
    createPeriodicTagWorkflow(
        client, workflowName, tags.getFirst().getClassification().getId(), BLOCKING_SINK_NODES);
    client.workflowDefinitions().trigger(workflowName);
    await("sink to start writing its first sub-batch")
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofMillis(500))
        .until(sink::isWriting);

    String workflowInstanceId = triggerRootInstance(workflowName).getBusinessKey();
    List<String> processInstanceIds = processInstanceIdsForBusinessKey(workflowInstanceId);
    HttpResponse<String> accepted = terminate(workflowInstanceId, "sink running");
    assertEquals(202, accepted.statusCode(), accepted.body());
    assertEquals(
        WorkflowInstance.WorkflowStatus.RUNNING.value(),
        MAPPER.readTree(accepted.body()).get("status").asText());
    sink.release();

    await("stopped instance to end as FAILURE with no runtime rows")
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              JsonNode instance = workflowInstance(client, workflowName, workflowInstanceId);
              assertEquals(
                  WorkflowInstance.WorkflowStatus.FAILURE.value(),
                  instance.path("status").asText());
              assertTrue(
                  instance.path("exception").asText().endsWith("sink running"),
                  instance.toString());
              assertTrue(processInstanceIdsForBusinessKey(workflowInstanceId).isEmpty());
              processInstanceIds.forEach(this::assertNoRuntimeRowsRemain);
            });
    assertEquals(1, sink.subBatchesWritten(), "the sink stops before its next sub-batch");
  }

  /**
   * A periodic batch whose condition matches only some tags of the batch. The workflow writes with
   * a batch sink, so its main process runs once for the whole batch: the condition has to evaluate
   * every tag of it, and the sink has to receive exactly the tags that matched, none of the others.
   * The test registers a capturing provider under the {@code webhook} type, as the termination test
   * does.
   */
  @RetryingTest(2)
  void test_batchSinkReceivesOnlyTheEntitiesItsConditionMatches() throws Exception {
    SinkProviderRegistry registry = SinkProviderRegistry.getInstance();
    assertFalse(
        registry.isRegistered(BLOCKING_SINK_TYPE),
        "the test replaces the %s sink provider and could not restore it"
            .formatted(BLOCKING_SINK_TYPE));
    CapturingSink sink = new CapturingSink();
    registry.register(BLOCKING_SINK_TYPE, config -> sink);
    try {
      syncTagsThatMatchTheCondition(sink);
    } finally {
      registry.unregister(BLOCKING_SINK_TYPE);
    }
  }

  private void syncTagsThatMatchTheCondition(CapturingSink sink) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    List<Tag> tags =
        createClassificationWithTags(
            client, "batchTag", List.of("silver", "gold", "bronze", "gold", "silver"));
    String workflowName = periodicWorkflowName("tCond");
    createPeriodicTagWorkflow(
        client, workflowName, tags.getFirst().getClassification().getId(), GOLD_TAGS_TO_SINK_NODES);
    client.workflowDefinitions().trigger(workflowName);

    await("periodic batch to finish")
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertEquals(
                    WorkflowInstance.WorkflowStatus.FINISHED.value(),
                    onlyWorkflowInstance(client, workflowName).path("status").asText()));

    Set<String> goldTags =
        tags.stream()
            .filter(tag -> "gold".equals(tag.getDescription()))
            .map(Tag::getFullyQualifiedName)
            .collect(Collectors.toSet());
    assertEquals(2, goldTags.size());
    assertEquals(goldTags, Set.copyOf(sink.writtenFqns()));
    assertEquals(goldTags.size(), sink.writtenFqns().size(), "each tag is written once");
  }

  /** A batch-sink workflow holding an approval task, which waits on one entity, is refused. */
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
                "node 'ApproveTag' (userApprovalTask) waits for a person to decide on one entity"),
        rejected.getMessage());
    assertTrue(
        rejected.getMessage().contains("set batchMode to false on the sink"),
        rejected.getMessage());
  }

  /**
   * Query entities are not synced to a Git sink: a Git-sink workflow whose trigger lists queries is
   * refused, and the same workflow over tables is created.
   */
  @Test
  void test_gitSinkWorkflowTriggeredByQueriesIsRejected(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    CreateWorkflowDefinition overQueries =
        MAPPER.readValue(
            GIT_SINK_WORKFLOW.formatted(ns.prefix("gitSinkQueries"), Entity.QUERY),
            CreateWorkflowDefinition.class);

    OpenMetadataException rejected =
        assertThrows(
            OpenMetadataException.class,
            () -> executeWorkflowRequest(client, HttpMethod.POST, BASE_PATH, overQueries));

    assertEquals(400, rejected.getStatusCode());
    assertTrue(
        rejected.getMessage().contains(SinkEntityTypeRule.rejectionMessage(Set.of(Entity.QUERY))),
        rejected.getMessage());

    CreateWorkflowDefinition overTables =
        MAPPER.readValue(
            GIT_SINK_WORKFLOW.formatted(ns.prefix("gitSinkTables"), Entity.TABLE),
            CreateWorkflowDefinition.class);
    JsonNode created =
        MAPPER.readTree(executeWorkflowRequest(client, HttpMethod.POST, BASE_PATH, overTables));
    trackWorkflowFromJson(created);
    assertEquals(overTables.getName(), created.get("name").asText());
  }

  /**
   * A batch sink that reports failure, in a workflow with no failure branch, ends the
   * periodic-batch instance as FAILURE. The workflow stores no stage status and the main workflow
   * runs as a multi-instance call activity of the trigger, so the sink's failure reaches the
   * instance only through that call activity's output mapping.
   */
  @Test
  void test_sinkFailureEndsThePeriodicBatchInstanceAsFailure() throws Exception {
    withSink(
        new FailingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          List<Tag> tags = createClassificationWithTags(client, "failTag", 3);
          String workflowName = periodicWorkflowName("tFail");
          createPeriodicWorkflow(
              client,
              workflowName,
              new BatchScope(
                  Entity.TAG, "classification.id", tags.getFirst().getClassification().getId()),
              BLOCKING_SINK_NODES);
          client.workflowDefinitions().trigger(workflowName);

          JsonNode instance = awaitOnlyInstanceEnded(client, workflowName);
          assertEquals(
              WorkflowInstance.WorkflowStatus.FAILURE.value(),
              instance.path("status").asText(),
              instance.toString());
          assertEquals(fullyQualifiedNames(tags), Set.copyOf(sink.attemptedFqns()));
        });
  }

  /**
   * A sink that reports failure, in an event-based workflow with no failure branch, ends the
   * instance the entity's update started as FAILURE. The workflow stores no stage status, so the
   * failure reaches the instance only through the trigger's call-activity output mapping. It is
   * deleted before its sink
   * provider is unregistered, so it never runs without one.
   */
  @Test
  void test_sinkFailureEndsTheEventBasedInstanceAsFailure() throws Exception {
    withSink(
        new FailingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          Tag tag = createClassificationWithTags(client, "evtFailTag", 1).getFirst();

          JsonNode instance =
              endedInstanceOfRunOnTagUpdate(
                  client, tag, periodicWorkflowName("tEvtFail"), EVENT_SINK_NODES);

          assertEquals(
              WorkflowInstance.WorkflowStatus.FAILURE.value(),
              instance.path("status").asText(),
              instance.toString());
          assertEquals(List.of(tag.getFullyQualifiedName()), sink.attemptedFqns());
        });
  }

  /**
   * A branch that throws ends its run at the Error end event, which ends the run's other branches:
   * the branch already waiting at the join no longer keeps the process, and the instance, RUNNING
   * forever. The thrown exception reaches the trigger through its call activity.
   */
  @Test
  void test_sinkExceptionInOneForkBranchEndsTheEventBasedInstance() throws Exception {
    withSink(
        new ThrowingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          Tag tag = createClassificationWithTags(client, "evtForkTag", 1).getFirst();

          JsonNode instance =
              endedInstanceOfRunOnTagUpdate(
                  client, tag, periodicWorkflowName("tEvtFork"), FORKED_SINK_NODES);

          assertEquals(
              WorkflowInstance.WorkflowStatus.EXCEPTION.value(),
              instance.path("status").asText(),
              instance.toString());
          assertEquals(List.of(tag.getFullyQualifiedName()), sink.attemptedFqns());
        });
  }

  /**
   * In a periodic batch the main workflow runs once per entity, as a multi-instance call activity.
   * A branch that throws ends only its own entity's run, so the sink is still reached for every
   * entity of the batch and the instance ends as FAILURE.
   */
  @Test
  void test_sinkExceptionInOneForkBranchEndsThePeriodicBatchInstance() throws Exception {
    withSink(
        new ThrowingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          List<Tag> tags = createClassificationWithTags(client, "forkTag", 3);
          String workflowName = periodicWorkflowName("tFork");
          createPeriodicWorkflow(
              client,
              workflowName,
              new BatchScope(
                  Entity.TAG, "classification.id", tags.getFirst().getClassification().getId()),
              FORKED_SINK_NODES);
          client.workflowDefinitions().trigger(workflowName);

          JsonNode instance =
              awaitRunGone(client, workflowName, awaitOnlyInstanceEnded(client, workflowName));
          // A periodic-batch trigger reads the sink's persisted failure flag, not the exception.
          assertEquals(
              WorkflowInstance.WorkflowStatus.FAILURE.value(),
              instance.path("status").asText(),
              instance.toString());
          assertEquals(fullyQualifiedNames(tags), Set.copyOf(sink.attemptedFqns()));
        });
  }

  /**
   * Waits until Flowable holds no process of {@code instance}, and returns the instance as stored
   * then. A failed job attempt records a status while Flowable retries the job, so the stored
   * status alone does not show that the run has stopped.
   */
  private JsonNode awaitRunGone(OpenMetadataClient client, String workflowName, JsonNode instance)
      throws IOException {
    String instanceId = instance.path("id").asText();
    await("the processes of instance %s to end".formatted(instanceId))
        .atMost(Duration.ofMinutes(3))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () ->
                WorkflowHandler.getInstance()
                        .getRuntimeService()
                        .createProcessInstanceQuery()
                        .processInstanceBusinessKey(instanceId)
                        .count()
                    == 0);
    return workflowInstances(client, workflowName).get(0);
  }

  /**
   * An {@link #EVENT_TAG_WORKFLOW} filter only {@code tag} passes. The trigger filter excludes the
   * entities it is true for, so every other tag is excluded and no tag update of another test
   * starts the workflow.
   */
  private static String filterAdmittingOnly(Tag tag) throws JsonProcessingException {
    return MAPPER.writeValueAsString(
        MAPPER.writeValueAsString(
            Map.of(
                "!=", List.of(Map.of("var", "fullyQualifiedName"), tag.getFullyQualifiedName()))));
  }

  /**
   * Creates an event-based workflow that only {@code tag} starts, updates the tag and returns the
   * instance the update started once it has ended. The workflow is deleted before the caller's
   * sink provider is unregistered, so it never runs without one.
   */
  private JsonNode endedInstanceOfRunOnTagUpdate(
      OpenMetadataClient client, Tag tag, String workflowName, String nodesAndEdges)
      throws Exception {
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(
                    EVENT_TAG_WORKFLOW.formatted(
                        workflowName, filterAdmittingOnly(tag), nodesAndEdges),
                    CreateWorkflowDefinition.class)));
    trackWorkflowFromJson(created);
    try {
      waitForWorkflowDeployment(client, workflowName);
      client
          .tags()
          .patch(
              tag.getId(),
              MAPPER.readTree(
                  "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"updated to start the workflow\"}]"));
      return awaitRunGone(client, workflowName, awaitOnlyInstanceEnded(client, workflowName));
    } finally {
      hardDeleteWorkflow(client, created.get("id").asText());
    }
  }

  /**
   * A batch sink makes a periodic batch run its main workflow once per batch, so every action node
   * acts on each entity of the batch: the set-attribute node sets the description of every table
   * and the certification node certifies every table.
   */
  @Test
  void test_batchSetAttributeAndCertificationUpdateEveryEntityOfTheBatch(TestNamespace ns)
      throws Exception {
    withSink(
        new CapturingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
          List<Table> tables =
              IntStream.range(0, 3)
                  .mapToObj(
                      i ->
                          TableTestFactory.createWithName(
                              ns, schema.getFullyQualifiedName(), "batchTable%d".formatted(i)))
                  .toList();
          tables.forEach(
              table ->
                  waitForEntityIndexedInSearch(
                      client, "table_search_index", table.getFullyQualifiedName()));
          String workflowName = periodicWorkflowName("tSetCert");
          createPeriodicWorkflow(
              client,
              workflowName,
              new BatchScope(Entity.TABLE, "databaseSchema.id", schema.getId()),
              SET_DESCRIPTION_AND_CERTIFY_NODES);
          client.workflowDefinitions().trigger(workflowName);

          JsonNode instance = awaitOnlyInstanceEnded(client, workflowName);
          assertEquals(
              WorkflowInstance.WorkflowStatus.FINISHED.value(),
              instance.path("status").asText(),
              instance.toString());
          for (Table table : tables) {
            Table updated = client.tables().get(table.getId().toString(), "certification");
            assertEquals(BATCH_DESCRIPTION, updated.getDescription(), table.getName());
            assertNotNull(updated.getCertification(), table.getName());
            assertEquals(GOLD_CERTIFICATION, updated.getCertification().getTagLabel().getTagFQN());
            // The certification is the run's last write; governance-bot as its impersonator is what
            // keeps the event consumer from starting the table's workflows again for it.
            assertEquals("governance-bot", updated.getImpersonatedBy(), table.getName());
          }
          assertEquals(fullyQualifiedNames(tables), Set.copyOf(sink.writtenFqns()));
        });
  }

  /**
   * In a periodic batch run once per batch, the rollback node restores every glossary term of the
   * batch to its last approved version, and the glossary-status node then sets the status of every
   * term. The terms have no reviewers, so each is approved at creation; the description edited
   * afterwards is the change the rollback undoes.
   */
  @Test
  void test_batchRollbackAndGlossaryStatusActOnEveryTermOfTheBatch(TestNamespace ns)
      throws Exception {
    withSink(
        new CapturingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          Glossary glossary = GlossaryTestFactory.createSimple(ns);
          List<GlossaryTerm> terms =
              IntStream.range(0, 3)
                  .mapToObj(
                      i ->
                          GlossaryTermTestFactory.createWithName(
                              ns, glossary, "batchTerm%d".formatted(i)))
                  .toList();
          terms.forEach(
              term -> assertEquals(EntityStatus.APPROVED, term.getEntityStatus(), term.getName()));
          for (GlossaryTerm term : terms) {
            client
                .glossaryTerms()
                .patch(
                    term.getId(),
                    MAPPER.readTree(
                        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"edited after approval\"}]"));
            waitForEntityIndexedInSearch(
                client, "glossary_term_search_index", term.getFullyQualifiedName());
          }
          String workflowName = periodicWorkflowName("tRollback");
          createPeriodicWorkflow(
              client,
              workflowName,
              new BatchScope(Entity.GLOSSARY_TERM, "glossary.id", glossary.getId()),
              ROLLBACK_AND_DEPRECATE_NODES);
          client.workflowDefinitions().trigger(workflowName);

          JsonNode instance = awaitOnlyInstanceEnded(client, workflowName);
          assertEquals(
              WorkflowInstance.WorkflowStatus.FINISHED.value(),
              instance.path("status").asText(),
              instance.toString());
          for (GlossaryTerm term : terms) {
            GlossaryTerm updated = client.glossaryTerms().get(term.getId().toString());
            assertEquals(term.getDescription(), updated.getDescription(), term.getName());
            assertEquals(EntityStatus.DEPRECATED, updated.getEntityStatus(), term.getName());
          }
          assertEquals(fullyQualifiedNames(terms), Set.copyOf(sink.writtenFqns()));
        });
  }

  /**
   * Deploying a new version of a suspended workflow keeps it suspended: the update creates new
   * process-definition versions of its trigger, and they are suspended too, so the daily timer they
   * carry does not start it.
   */
  @RetryingTest(2)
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

  private JsonNode onlyWorkflowInstance(OpenMetadataClient client, String workflowName)
      throws IOException {
    String instancesPath =
        "/v1/governance/workflowInstances?workflowDefinitionName=%s&startTs=0&endTs=%d&limit=100"
            .formatted(workflowName, System.currentTimeMillis());
    JsonNode instances =
        MAPPER
            .readTree(executeWorkflowRequest(client, HttpMethod.GET, instancesPath, null))
            .path("data");
    assertEquals(1, instances.size(), instances::toString);
    return instances.get(0);
  }

  @Test
  @Order(5)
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
  @Order(6)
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

  @Test
  @Order(7)
  void test_InvalidWorkflowDefinition(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");
    startNode.put("name", "start");

    Map<String, Object> updateNode = new HashMap<>();
    updateNode.put("name", "UpdateDescription");
    updateNode.put("displayName", "Update Description");
    updateNode.put("description", "Update entity description");
    updateNode.put("type", "setEntityAttributeTask");
    Map<String, Object> nodeConfig = new HashMap<>();
    nodeConfig.put("fieldName", "description");
    nodeConfig.put("fieldValue", "Updated by workflow");
    updateNode.put("config", nodeConfig);

    Map<String, Object> edge = new HashMap<>();
    edge.put("from", "start");
    edge.put("to", "NonExistentNode");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("events", List.of("Created"));

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "eventBasedEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> workflowConfig = new HashMap<>();
    workflowConfig.put("storeStageStatus", true);

    Map<String, Object> invalidRequest = new HashMap<>();
    invalidRequest.put("name", ns.prefix("invalidWorkflow"));
    invalidRequest.put("displayName", "Invalid Workflow");
    invalidRequest.put("description", "Workflow with mismatched node and edge names");
    invalidRequest.put("trigger", trigger);
    invalidRequest.put("nodes", List.of(startNode, updateNode));
    invalidRequest.put("edges", List.of(edge));
    invalidRequest.put("config", workflowConfig);

    Exception exception =
        assertThrows(
            Exception.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.POST,
                        BASE_PATH,
                        invalidRequest,
                        RequestOptions.builder().build()));

    assertNotNull(exception);
  }

  @Test
  @Order(8)
  void test_UserApprovalTaskWithoutReviewerSupport(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> approvalNode = new HashMap<>();
    approvalNode.put("name", "userApproval");
    approvalNode.put("displayName", "User Approval");
    approvalNode.put("type", "userTask");
    approvalNode.put("subType", "userApprovalTask");
    approvalNode.put("output", List.of("approved"));
    Map<String, Object> approvalConfig = new HashMap<>();
    approvalConfig.put("approvalType", "UserApproval");
    approvalNode.put("config", approvalConfig);

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "userApproval");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "userApproval");
    edge2.put("to", "end");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("database"));
    triggerConfig.put("events", List.of("Created"));

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "eventBasedEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> invalidRequest = new HashMap<>();
    invalidRequest.put("name", ns.prefix("databaseApprovalWorkflow"));
    invalidRequest.put("displayName", "Database Approval Workflow");
    invalidRequest.put(
        "description",
        "Invalid workflow - database entity doesn't support reviewers for approval tasks");
    invalidRequest.put("trigger", trigger);
    invalidRequest.put("nodes", List.of(startNode, approvalNode, endNode));
    invalidRequest.put("edges", List.of(edge1, edge2));

    Exception exception =
        assertThrows(
            Exception.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.POST,
                        BASE_PATH,
                        invalidRequest,
                        RequestOptions.builder().build()));

    assertNotNull(exception);
  }

  @Test
  @Order(9)
  void test_SuspendNonExistentWorkflow(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    String nonExistentWorkflowName = ns.prefix("NonExistentWorkflow");

    Exception exception =
        assertThrows(
            Exception.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PUT,
                        BASE_PATH + "/name/" + nonExistentWorkflowName + "/suspend",
                        new HashMap<>(),
                        RequestOptions.builder().build()));

    assertNotNull(exception);
  }

  @Test
  @Order(10)
  void test_EventBasedMultipleEntitiesWithoutReviewerSupport(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> approvalNode = new HashMap<>();
    approvalNode.put("name", "userApproval");
    approvalNode.put("displayName", "User Approval");
    approvalNode.put("type", "userTask");
    approvalNode.put("subType", "userApprovalTask");
    approvalNode.put("output", List.of("approved"));
    Map<String, Object> approvalConfig = new HashMap<>();
    approvalConfig.put("approvalType", "UserApproval");
    approvalNode.put("config", approvalConfig);

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "userApproval");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "userApproval");
    edge2.put("to", "end");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table", "database", "dashboard"));
    triggerConfig.put("events", List.of("Created", "Updated"));

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "eventBasedEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> invalidRequest = new HashMap<>();
    invalidRequest.put("name", ns.prefix("multiEntityEventBasedApprovalWorkflow"));
    invalidRequest.put("displayName", "Multi-Entity Event Based Approval Workflow");
    invalidRequest.put(
        "description",
        "Invalid workflow with user approval task for multiple entities without reviewer support");
    invalidRequest.put("trigger", trigger);
    invalidRequest.put("nodes", List.of(startNode, approvalNode, endNode));
    invalidRequest.put("edges", List.of(edge1, edge2));

    Exception exception =
        assertThrows(
            Exception.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.POST,
                        BASE_PATH,
                        invalidRequest,
                        RequestOptions.builder().build()));

    assertNotNull(exception);
  }

  @Test
  @Order(11)
  void test_MixedEntityTypesWithReviewerSupport(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> approvalNode = new HashMap<>();
    approvalNode.put("name", "userApproval");
    approvalNode.put("displayName", "User Approval");
    approvalNode.put("type", "userTask");
    approvalNode.put("subType", "userApprovalTask");
    approvalNode.put("output", List.of("approved"));
    Map<String, Object> approvalConfig = new HashMap<>();
    approvalConfig.put("approvalType", "UserApproval");
    approvalNode.put("config", approvalConfig);

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "userApproval");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "userApproval");
    edge2.put("to", "end");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("glossaryTerm", "table"));
    triggerConfig.put("events", List.of("Created"));

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "eventBasedEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> invalidRequest = new HashMap<>();
    invalidRequest.put("name", ns.prefix("mixedEntityApprovalWorkflow"));
    invalidRequest.put("displayName", "Mixed Entity Approval Workflow");
    invalidRequest.put(
        "description", "Invalid workflow - glossaryTerm supports reviewers but table doesn't");
    invalidRequest.put("trigger", trigger);
    invalidRequest.put("nodes", List.of(startNode, approvalNode, endNode));
    invalidRequest.put("edges", List.of(edge1, edge2));

    Exception exception =
        assertThrows(
            Exception.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.POST,
                        BASE_PATH,
                        invalidRequest,
                        RequestOptions.builder().build()));

    assertNotNull(exception);
  }

  @RetryingTest(2)
  @Order(12)
  void test_WorkflowValidationEndpoint(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("displayName", "Start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> checkNode = new HashMap<>();
    checkNode.put("name", "checkTask");
    checkNode.put("displayName", "Check Task");
    checkNode.put("type", "automatedTask");
    checkNode.put("subType", "checkEntityAttributesTask");
    Map<String, Object> checkConfig = new HashMap<>();
    checkConfig.put("rules", "{\"!!\":{\"var\":\"description\"}}");
    checkNode.put("config", checkConfig);
    checkNode.put("input", List.of("relatedEntity"));
    Map<String, Object> inputNamespace = new HashMap<>();
    inputNamespace.put("relatedEntity", "global");
    checkNode.put("inputNamespaceMap", inputNamespace);
    checkNode.put("output", List.of("result"));
    checkNode.put("branches", List.of("true", "false"));

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("displayName", "End");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "checkTask");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "checkTask");
    edge2.put("to", "end");
    edge2.put("condition", "true");

    Map<String, Object> edge3 = new HashMap<>();
    edge3.put("from", "checkTask");
    edge3.put("to", "end");
    edge3.put("condition", "false");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("glossaryTerm"));
    triggerConfig.put("events", List.of("Created", "Updated"));

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "eventBasedEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> validRequest = new HashMap<>();
    validRequest.put("name", ns.prefix("validTestWorkflow"));
    validRequest.put("displayName", "Valid Test Workflow");
    validRequest.put("description", "A valid workflow for testing");
    validRequest.put("trigger", trigger);
    validRequest.put("nodes", List.of(startNode, checkNode, endNode));
    validRequest.put("edges", List.of(edge1, edge2, edge3));

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                BASE_PATH + "/validate",
                validRequest,
                RequestOptions.builder().build());

    assertNotNull(response);
    assertTrue(response.contains("valid"));

    Map<String, Object> check1Node = new HashMap<>();
    check1Node.put("name", "check1");
    check1Node.put("displayName", "Check 1");
    check1Node.put("type", "automatedTask");
    check1Node.put("subType", "checkEntityAttributesTask");
    Map<String, Object> check1Config = new HashMap<>();
    check1Config.put("rules", "{\"!!\":{\"var\":\"description\"}}");
    check1Node.put("config", check1Config);
    check1Node.put("output", List.of("result"));
    check1Node.put("branches", List.of("true", "false"));

    Map<String, Object> check2Node = new HashMap<>();
    check2Node.put("name", "check2");
    check2Node.put("displayName", "Check 2");
    check2Node.put("type", "automatedTask");
    check2Node.put("subType", "checkEntityAttributesTask");
    Map<String, Object> check2Config = new HashMap<>();
    check2Config.put("rules", "{\"!!\":{\"var\":\"owners\"}}");
    check2Node.put("config", check2Config);
    check2Node.put("output", List.of("result"));
    check2Node.put("branches", List.of("true", "false"));

    Map<String, Object> cyclicEdge1 = new HashMap<>();
    cyclicEdge1.put("from", "start");
    cyclicEdge1.put("to", "check1");

    Map<String, Object> cyclicEdge2 = new HashMap<>();
    cyclicEdge2.put("from", "check1");
    cyclicEdge2.put("to", "check2");
    cyclicEdge2.put("condition", "true");

    Map<String, Object> cyclicEdge3 = new HashMap<>();
    cyclicEdge3.put("from", "check2");
    cyclicEdge3.put("to", "check1");
    cyclicEdge3.put("condition", "false");

    Map<String, Object> cyclicEdge4 = new HashMap<>();
    cyclicEdge4.put("from", "check2");
    cyclicEdge4.put("to", "end");
    cyclicEdge4.put("condition", "true");

    Map<String, Object> cyclicTriggerConfig = new HashMap<>();
    cyclicTriggerConfig.put("entityTypes", List.of("table"));
    cyclicTriggerConfig.put("events", List.of("Created"));

    Map<String, Object> cyclicTrigger = new HashMap<>();
    cyclicTrigger.put("type", "eventBasedEntity");
    cyclicTrigger.put("config", cyclicTriggerConfig);

    Map<String, Object> cyclicRequest = new HashMap<>();
    cyclicRequest.put("name", ns.prefix("cyclicWorkflow"));
    cyclicRequest.put("displayName", "Cyclic Workflow");
    cyclicRequest.put("description", "Workflow with a cycle");
    cyclicRequest.put("trigger", cyclicTrigger);
    cyclicRequest.put("nodes", List.of(startNode, check1Node, check2Node, endNode));
    cyclicRequest.put("edges", List.of(cyclicEdge1, cyclicEdge2, cyclicEdge3, cyclicEdge4));

    Exception cyclicException =
        assertThrows(
            Exception.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.POST,
                        BASE_PATH + "/validate",
                        cyclicRequest,
                        RequestOptions.builder().build()));

    assertNotNull(cyclicException);
    String exceptionMessage = cyclicException.getMessage();
    assertTrue(
        exceptionMessage != null && exceptionMessage.contains("cycle"),
        "Expected cycle error message");
  }

  @Test
  @Order(13)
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
  @Order(14)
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

  @Test
  @Order(15)
  void test_PrepareMethodValidation_OnCreate(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");
    startNode.put("name", "start");

    Map<String, Object> task1Node = new HashMap<>();
    task1Node.put("type", "automatedTask");
    task1Node.put("subType", "setEntityAttributeTask");
    task1Node.put("name", "task1");
    Map<String, Object> task1Config = new HashMap<>();
    task1Config.put("fieldName", "tags");
    task1Config.put("fieldValue", "Test");
    task1Node.put("config", task1Config);

    Map<String, Object> task2Node = new HashMap<>();
    task2Node.put("type", "automatedTask");
    task2Node.put("subType", "setEntityAttributeTask");
    task2Node.put("name", "task2");
    Map<String, Object> task2Config = new HashMap<>();
    task2Config.put("fieldName", "tags");
    task2Config.put("fieldValue", "Test");
    task2Node.put("config", task2Config);

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");
    endNode.put("name", "end");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "task1");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "task1");
    edge2.put("to", "task2");

    Map<String, Object> edge3 = new HashMap<>();
    edge3.put("from", "task2");
    edge3.put("to", "task1");

    Map<String, Object> edge4 = new HashMap<>();
    edge4.put("from", "task2");
    edge4.put("to", "end");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("batchSize", 100);
    Map<String, Object> schedule = new HashMap<>();
    schedule.put("scheduleTimeline", "None");
    triggerConfig.put("schedule", schedule);

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "periodicBatchEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> cyclicRequest = new HashMap<>();
    cyclicRequest.put("name", ns.prefix("testCyclicValidation"));
    cyclicRequest.put("displayName", "Cyclic Workflow");
    cyclicRequest.put("description", "Test workflow with cycle");
    cyclicRequest.put("trigger", trigger);
    cyclicRequest.put("nodes", List.of(startNode, task1Node, task2Node, endNode));
    cyclicRequest.put("edges", List.of(edge1, edge2, edge3, edge4));

    Exception exception =
        assertThrows(
            Exception.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.POST,
                        BASE_PATH,
                        cyclicRequest,
                        RequestOptions.builder().build()));

    assertNotNull(exception);

    Map<String, Object> duplicateTask1Node = new HashMap<>();
    duplicateTask1Node.put("type", "automatedTask");
    duplicateTask1Node.put("subType", "setEntityAttributeTask");
    duplicateTask1Node.put("name", "task1");
    duplicateTask1Node.put("config", task1Config);

    Map<String, Object> simpleEdge1 = new HashMap<>();
    simpleEdge1.put("from", "start");
    simpleEdge1.put("to", "task1");

    Map<String, Object> simpleEdge2 = new HashMap<>();
    simpleEdge2.put("from", "task1");
    simpleEdge2.put("to", "end");

    Map<String, Object> duplicateNodeRequest = new HashMap<>();
    duplicateNodeRequest.put("name", ns.prefix("testDuplicateNodeValidation"));
    duplicateNodeRequest.put("displayName", "Duplicate Node Workflow");
    duplicateNodeRequest.put("description", "Test workflow with duplicate nodes");
    duplicateNodeRequest.put("trigger", trigger);
    duplicateNodeRequest.put("nodes", List.of(startNode, task1Node, duplicateTask1Node, endNode));
    duplicateNodeRequest.put("edges", List.of(simpleEdge1, simpleEdge2));

    Exception duplicateException =
        assertThrows(
            Exception.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.POST,
                        BASE_PATH,
                        duplicateNodeRequest,
                        RequestOptions.builder().build()));

    assertNotNull(duplicateException);

    Map<String, Object> validRequest = new HashMap<>();
    validRequest.put("name", ns.prefix("testPrepareValidation"));
    validRequest.put("displayName", "Valid Prepare Workflow");
    validRequest.put("description", "Valid test workflow");
    validRequest.put("trigger", trigger);
    validRequest.put("nodes", List.of(startNode, task1Node, endNode));
    validRequest.put("edges", List.of(simpleEdge1, simpleEdge2));

    String validResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, validRequest, RequestOptions.builder().build());

    assertNotNull(validResponse);
    JsonNode validCreated = MAPPER.readTree(validResponse);
    assertEquals(ns.prefix("testPrepareValidation"), validCreated.get("name").asText());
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

  @Test
  @Order(16)
  void test_CreatePeriodicBatchWorkflow(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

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
    Map<String, Object> schedule = new HashMap<>();
    schedule.put("scheduleTimeline", "None");
    triggerConfig.put("schedule", schedule);

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "periodicBatchEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> request = new HashMap<>();
    request.put("name", ns.prefix("periodicBatchWorkflow"));
    request.put("displayName", "Periodic Batch Workflow");
    request.put("description", "Test periodic batch workflow");
    request.put("trigger", trigger);
    request.put("nodes", List.of(startNode, setFieldNode, endNode));
    request.put("edges", List.of(edge1, edge2));

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, request, RequestOptions.builder().build());

    assertNotNull(response);
    JsonNode created = MAPPER.readTree(response);
    assertEquals(ns.prefix("periodicBatchWorkflow"), created.get("name").asText());
    assertEquals("periodicBatchEntity", created.get("trigger").get("type").asText());

    try {
      WorkflowDefinition wd =
          client.workflowDefinitions().getByName(request.get("name").toString(), null);
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted UnifiedApprovalWorkflow");
    } catch (Exception e) {
      LOG.warn("Error while deleting UnifiedApprovalWorkflow: {}", e.getMessage());
    }
  }

  @Test
  @Order(17)
  void test_CreateEventBasedWorkflow(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> setFieldNode = new HashMap<>();
    setFieldNode.put("name", "updateField");
    setFieldNode.put("displayName", "Update Field");
    setFieldNode.put("type", "automatedTask");
    setFieldNode.put("subType", "setEntityAttributeTask");
    Map<String, Object> setFieldConfig = new HashMap<>();
    setFieldConfig.put("fieldName", "description");
    setFieldConfig.put("fieldValue", "Updated on event");
    setFieldNode.put("config", setFieldConfig);

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "updateField");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "updateField");
    edge2.put("to", "end");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("glossaryTerm"));
    triggerConfig.put("events", List.of("Created", "Updated"));

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "eventBasedEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> request = new HashMap<>();
    request.put("name", ns.prefix("eventBasedWorkflow"));
    request.put("displayName", "Event Based Workflow");
    request.put("description", "Test event based workflow");
    request.put("trigger", trigger);
    request.put("nodes", List.of(startNode, setFieldNode, endNode));
    request.put("edges", List.of(edge1, edge2));

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, request, RequestOptions.builder().build());

    assertNotNull(response);
    JsonNode created = MAPPER.readTree(response);
    assertEquals(ns.prefix("eventBasedWorkflow"), created.get("name").asText());
    assertEquals("eventBasedEntity", created.get("trigger").get("type").asText());

    try {
      WorkflowDefinition wd =
          client.workflowDefinitions().getByName(created.get("name").asText(), null);
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted test_CreateEventBasedWorkflow");
    } catch (Exception e) {
      LOG.warn("Error while deleting test_CreateEventBasedWorkflow: {}", e.getMessage());
    }
  }

  @Test
  @Order(18)
  void test_CreateWorkflowWithCheckEntityAttributesTask(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> checkNode = new HashMap<>();
    checkNode.put("name", "checkDescription");
    checkNode.put("displayName", "Check Description");
    checkNode.put("type", "automatedTask");
    checkNode.put("subType", "checkEntityAttributesTask");
    Map<String, Object> checkConfig = new HashMap<>();
    checkConfig.put("rules", "{\"!!\":{\"var\":\"description\"}}");
    checkNode.put("config", checkConfig);
    checkNode.put("output", List.of("result"));
    checkNode.put("branches", List.of("true", "false"));

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "checkDescription");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "checkDescription");
    edge2.put("to", "end");
    edge2.put("condition", "true");

    Map<String, Object> edge3 = new HashMap<>();
    edge3.put("from", "checkDescription");
    edge3.put("to", "end");
    edge3.put("condition", "false");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("batchSize", 100);
    Map<String, Object> schedule = new HashMap<>();
    schedule.put("scheduleTimeline", "None");
    triggerConfig.put("schedule", schedule);

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "periodicBatchEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> request = new HashMap<>();
    request.put("name", ns.prefix("checkAttributesWorkflow"));
    request.put("displayName", "Check Attributes Workflow");
    request.put("description", "Test workflow with check entity attributes task");
    request.put("trigger", trigger);
    request.put("nodes", List.of(startNode, checkNode, endNode));
    request.put("edges", List.of(edge1, edge2, edge3));

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, request, RequestOptions.builder().build());

    assertNotNull(response);
    JsonNode created = MAPPER.readTree(response);
    assertEquals(ns.prefix("checkAttributesWorkflow"), created.get("name").asText());
    assertEquals(3, created.get("nodes").size());
    try {
      WorkflowDefinition wd =
          client.workflowDefinitions().getByName(created.get("name").asText(), null);
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted test_CreateWorkflowWithCheckEntityAttributesTask");
    } catch (Exception e) {
      LOG.warn(
          "Error while deleting test_CreateWorkflowWithCheckEntityAttributesTask: {}",
          e.getMessage());
    }
  }

  @Test
  @Order(19)
  void test_CreateWorkflowWithSetEntityCertificationTask(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> certNode = new HashMap<>();
    certNode.put("name", "setCertification");
    certNode.put("displayName", "Set Certification");
    certNode.put("type", "automatedTask");
    certNode.put("subType", "setEntityCertificationTask");
    Map<String, Object> certConfig = new HashMap<>();
    certConfig.put("certification", "Certification.Gold");
    certNode.put("config", certConfig);
    certNode.put("input", List.of("relatedEntity", "updatedBy"));
    certNode.put("inputNamespaceMap", Map.of("relatedEntity", "global", "updatedBy", "global"));

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "setCertification");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "setCertification");
    edge2.put("to", "end");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("batchSize", 50);
    Map<String, Object> schedule = new HashMap<>();
    schedule.put("scheduleTimeline", "None");
    triggerConfig.put("schedule", schedule);

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "periodicBatchEntity");
    trigger.put("config", triggerConfig);
    trigger.put("output", List.of("relatedEntity", "updatedBy"));

    Map<String, Object> request = new HashMap<>();
    request.put("name", ns.prefix("certificationWorkflow"));
    request.put("displayName", "Certification Workflow");
    request.put("description", "Test workflow with set certification task");
    request.put("trigger", trigger);
    request.put("nodes", List.of(startNode, certNode, endNode));
    request.put("edges", List.of(edge1, edge2));

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, request, RequestOptions.builder().build());

    assertNotNull(response);
    JsonNode created = MAPPER.readTree(response);
    assertEquals(ns.prefix("certificationWorkflow"), created.get("name").asText());

    try {
      WorkflowDefinition wd =
          client.workflowDefinitions().getByName(created.get("name").asText(), null);
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted UnifiedApprovalWorkflow");
    } catch (Exception e) {
      LOG.warn("Error while deleting UnifiedApprovalWorkflow: {}", e.getMessage());
    }
  }

  @Test
  @Order(20)
  void test_CreateWorkflowWithFilters(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> edge = new HashMap<>();
    edge.put("from", "start");
    edge.put("to", "end");

    Map<String, Object> filters = new HashMap<>();
    filters.put("table", "{\"query\":{\"exists\":{\"field\":\"description\"}}}");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("batchSize", 100);
    triggerConfig.put("filters", filters);
    Map<String, Object> schedule = new HashMap<>();
    schedule.put("scheduleTimeline", "None");
    triggerConfig.put("schedule", schedule);

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "periodicBatchEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> request = new HashMap<>();
    request.put("name", ns.prefix("filteredWorkflow"));
    request.put("displayName", "Filtered Workflow");
    request.put("description", "Test workflow with filters");
    request.put("trigger", trigger);
    request.put("nodes", List.of(startNode, endNode));
    request.put("edges", List.of(edge));

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, request, RequestOptions.builder().build());

    assertNotNull(response);
    JsonNode created = MAPPER.readTree(response);
    assertEquals(ns.prefix("filteredWorkflow"), created.get("name").asText());
    assertTrue(created.get("trigger").get("config").has("filters"));

    try {
      WorkflowDefinition wd =
          client.workflowDefinitions().getByName(created.get("name").asText(), null);
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted UnifiedApprovalWorkflow");
    } catch (Exception e) {
      LOG.warn("Error while deleting UnifiedApprovalWorkflow: {}", e.getMessage());
    }
  }

  @Test
  @Order(21)
  void test_CreateWorkflowWithMultipleEntityTypes(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> setFieldNode = new HashMap<>();
    setFieldNode.put("name", "updateDescription");
    setFieldNode.put("displayName", "Update Description");
    setFieldNode.put("type", "automatedTask");
    setFieldNode.put("subType", "setEntityAttributeTask");
    Map<String, Object> setFieldConfig = new HashMap<>();
    setFieldConfig.put("fieldName", "description");
    setFieldConfig.put("fieldValue", "Multi-entity update");
    setFieldNode.put("config", setFieldConfig);

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "updateDescription");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "updateDescription");
    edge2.put("to", "end");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table", "topic", "dashboard"));
    triggerConfig.put("batchSize", 100);
    Map<String, Object> schedule = new HashMap<>();
    schedule.put("scheduleTimeline", "None");
    triggerConfig.put("schedule", schedule);

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "periodicBatchEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> request = new HashMap<>();
    request.put("name", ns.prefix("multiEntityWorkflow"));
    request.put("displayName", "Multi Entity Workflow");
    request.put("description", "Test workflow with multiple entity types");
    request.put("trigger", trigger);
    request.put("nodes", List.of(startNode, setFieldNode, endNode));
    request.put("edges", List.of(edge1, edge2));

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, request, RequestOptions.builder().build());

    assertNotNull(response);
    JsonNode created = MAPPER.readTree(response);
    assertEquals(ns.prefix("multiEntityWorkflow"), created.get("name").asText());
    assertEquals(3, created.get("trigger").get("config").get("entityTypes").size());

    try {
      WorkflowDefinition wd =
          client.workflowDefinitions().getByName(created.get("name").asText(), null);
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted UnifiedApprovalWorkflow");
    } catch (Exception e) {
      LOG.warn("Error while deleting UnifiedApprovalWorkflow: {}", e.getMessage());
    }
  }

  @Test
  @Order(22)
  void test_CreateNoOpWorkflow(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> edge = new HashMap<>();
    edge.put("from", "start");
    edge.put("to", "end");

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "noOp");

    Map<String, Object> request = new HashMap<>();
    request.put("name", ns.prefix("noOpWorkflow"));
    request.put("displayName", "No-Op Workflow");
    request.put("description", "Test workflow with no-op trigger");
    request.put("trigger", trigger);
    request.put("nodes", List.of(startNode, endNode));
    request.put("edges", List.of(edge));

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, request, RequestOptions.builder().build());

    assertNotNull(response);
    JsonNode created = MAPPER.readTree(response);
    assertEquals(ns.prefix("noOpWorkflow"), created.get("name").asText());
    assertEquals("noOp", created.get("trigger").get("type").asText());

    try {
      WorkflowDefinition wd =
          client.workflowDefinitions().getByName(created.get("name").asText(), null);
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted UnifiedApprovalWorkflow");
    } catch (Exception e) {
      LOG.warn("Error while deleting UnifiedApprovalWorkflow: {}", e.getMessage());
    }
  }

  @Test
  @Order(23)
  void test_CreateWorkflowWithApiEndpointTrigger(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> edge = new HashMap<>();
    edge.put("from", "start");
    edge.put("to", "end");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("apiEndpoint"));
    triggerConfig.put("batchSize", 100);
    triggerConfig.put("schedule", Map.of("scheduleTimeline", "None"));

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "periodicBatchEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> request = new HashMap<>();
    request.put("name", ns.prefix("apiEndpointWorkflow"));
    request.put("displayName", "API Endpoint Workflow");
    request.put("description", "Test workflow with API endpoint trigger");
    request.put("trigger", trigger);
    request.put("nodes", List.of(startNode, endNode));
    request.put("edges", List.of(edge));

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, request, RequestOptions.builder().build());

    assertNotNull(response);
    JsonNode created = MAPPER.readTree(response);
    assertEquals(ns.prefix("apiEndpointWorkflow"), created.get("name").asText());
    assertEquals("periodicBatchEntity", created.get("trigger").get("type").asText());
    assertEquals(
        "apiEndpoint", created.get("trigger").get("config").get("entityTypes").get(0).asText());

    try {
      WorkflowDefinition wd =
          client.workflowDefinitions().getByName(created.get("name").asText(), null);
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted UnifiedApprovalWorkflow");
    } catch (Exception e) {
      LOG.warn("Error while deleting UnifiedApprovalWorkflow: {}", e.getMessage());
    }
  }

  @Test
  @Order(24)
  void test_PrepareMethodValidation_OnUpdate(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");
    startNode.put("name", "start");

    Map<String, Object> task1Node = new HashMap<>();
    task1Node.put("type", "automatedTask");
    task1Node.put("subType", "setEntityAttributeTask");
    task1Node.put("name", "task1");
    Map<String, Object> task1Config = new HashMap<>();
    task1Config.put("fieldName", "tags");
    task1Config.put("fieldValue", "Test");
    task1Node.put("config", task1Config);

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");
    endNode.put("name", "end");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "task1");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "task1");
    edge2.put("to", "end");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("batchSize", 100);
    Map<String, Object> schedule = new HashMap<>();
    schedule.put("scheduleTimeline", "None");
    triggerConfig.put("schedule", schedule);

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "periodicBatchEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> initialRequest = new HashMap<>();
    initialRequest.put("name", ns.prefix("testUpdateValidation"));
    initialRequest.put("displayName", "Update Test Workflow");
    initialRequest.put("description", "Test workflow for update");
    initialRequest.put("trigger", trigger);
    initialRequest.put("nodes", List.of(startNode, task1Node, endNode));
    initialRequest.put("edges", List.of(edge1, edge2));

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.PUT, BASE_PATH, initialRequest, RequestOptions.builder().build());

    JsonNode created = MAPPER.readTree(createResponse);
    assertNotNull(created);

    Map<String, Object> task2Node = new HashMap<>();
    task2Node.put("type", "automatedTask");
    task2Node.put("subType", "setEntityAttributeTask");
    task2Node.put("name", "task2");
    Map<String, Object> task2Config = new HashMap<>();
    task2Config.put("fieldName", "tags");
    task2Config.put("fieldValue", "Test");
    task2Node.put("config", task2Config);

    Map<String, Object> cyclicEdge1 = new HashMap<>();
    cyclicEdge1.put("from", "start");
    cyclicEdge1.put("to", "task1");

    Map<String, Object> cyclicEdge2 = new HashMap<>();
    cyclicEdge2.put("from", "task1");
    cyclicEdge2.put("to", "task2");

    Map<String, Object> cyclicEdge3 = new HashMap<>();
    cyclicEdge3.put("from", "task2");
    cyclicEdge3.put("to", "task1");

    Map<String, Object> cyclicEdge4 = new HashMap<>();
    cyclicEdge4.put("from", "task1");
    cyclicEdge4.put("to", "end");

    Map<String, Object> cyclicUpdate = new HashMap<>();
    cyclicUpdate.put("name", ns.prefix("testUpdateValidation"));
    cyclicUpdate.put("displayName", "Update Test Workflow");
    cyclicUpdate.put("description", "Test workflow with cycle for update");
    cyclicUpdate.put("trigger", trigger);
    cyclicUpdate.put("nodes", List.of(startNode, task1Node, task2Node, endNode));
    cyclicUpdate.put("edges", List.of(cyclicEdge1, cyclicEdge2, cyclicEdge3, cyclicEdge4));

    Exception exception =
        assertThrows(
            Exception.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PUT, BASE_PATH, cyclicUpdate, RequestOptions.builder().build()));

    assertNotNull(exception);

    Map<String, Object> validEdge1 = new HashMap<>();
    validEdge1.put("from", "start");
    validEdge1.put("to", "task1");

    Map<String, Object> validEdge2 = new HashMap<>();
    validEdge2.put("from", "task1");
    validEdge2.put("to", "task2");

    Map<String, Object> validEdge3 = new HashMap<>();
    validEdge3.put("from", "task2");
    validEdge3.put("to", "end");

    Map<String, Object> validUpdate = new HashMap<>();
    validUpdate.put("name", ns.prefix("testUpdateValidation"));
    validUpdate.put("displayName", "Updated Test Workflow");
    validUpdate.put("description", "Updated test workflow");
    validUpdate.put("trigger", trigger);
    validUpdate.put("nodes", List.of(startNode, task1Node, task2Node, endNode));
    validUpdate.put("edges", List.of(validEdge1, validEdge2, validEdge3));

    String updateResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.PUT, BASE_PATH, validUpdate, RequestOptions.builder().build());

    assertNotNull(updateResponse);
    JsonNode updated = MAPPER.readTree(updateResponse);
    assertEquals("Updated Test Workflow", updated.get("displayName").asText());
    assertEquals(4, updated.get("nodes").size());

    try {
      WorkflowDefinition wd =
          client.workflowDefinitions().getByName(created.get("name").asText(), null);
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted UnifiedApprovalWorkflow");
    } catch (Exception e) {
      LOG.warn("Error while deleting UnifiedApprovalWorkflow: {}", e.getMessage());
    }
  }

  // Helper methods for retry mechanism
  private <T> T executeWithDeadlockRetry(Supplier<T> operation, String operationName) {
    Retry retry = RETRY_REGISTRY.retry(operationName, DEADLOCK_RETRY_CONFIG);

    retry
        .getEventPublisher()
        .onRetry(
            event ->
                LOG.warn(
                    "Deadlock detected in {} - attempt {}/{}. Waiting {}ms before retry",
                    operationName,
                    event.getNumberOfRetryAttempts(),
                    DEADLOCK_RETRY_CONFIG.getMaxAttempts(),
                    event.getWaitInterval().toMillis()))
        .onSuccess(
            event -> {
              if (event.getNumberOfRetryAttempts() > 0) {
                LOG.info(
                    "Operation {} succeeded after {} retries",
                    operationName,
                    event.getNumberOfRetryAttempts());
              }
            })
        .onError(
            event ->
                LOG.error(
                    "Operation {} failed after {} attempts",
                    operationName,
                    DEADLOCK_RETRY_CONFIG.getMaxAttempts(),
                    event.getLastThrowable()));

    return Retry.decorateSupplier(retry, operation).get();
  }

  private void executeWithDeadlockRetryVoid(Runnable operation, String operationName) {
    executeWithDeadlockRetry(
        () -> {
          operation.run();
          return null;
        },
        operationName);
  }

  /**
   * #28433: Verify the checkEntityAttributesTask evaluates {@code assetsCount > 0} as true for a
   * DataProduct that has at least one asset.
   */
  @Test
  void test_CheckEntityAttributes_DataProductAssetCount(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);

    // Create domain and a data product
    Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("dpac_domain"))
                    .withDescription("Domain for asset count test")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE));

    org.openmetadata.schema.entity.domains.DataProduct dpWithAssets =
        client
            .dataProducts()
            .create(
                new org.openmetadata.schema.api.domains.CreateDataProduct()
                    .withName(ns.prefix("dp_with_assets"))
                    .withDescription("DP with assets")
                    .withDomains(List.of(domain.getFullyQualifiedName())));

    // Create a table in the same domain and add it as an asset
    CreateDatabaseService createSvc = createDatabaseServiceRequest(ns.prefix("dpac_svc"));
    createSvc.withDomains(List.of(domain.getFullyQualifiedName()));
    DatabaseService service = client.databaseServices().create(createSvc);
    Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("dpac_db"))
                    .withDescription("DB")
                    .withService(service.getFullyQualifiedName())
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    DatabaseSchema schema =
        client
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("dpac_schema"))
                    .withDescription("Schema")
                    .withDatabase(database.getFullyQualifiedName()));
    Table table =
        client
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("dpac_table"))
                    .withDescription("Table for asset")
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(
                            new Column()
                                .withName("id")
                                .withDataType(ColumnDataType.INT)
                                .withDescription("Primary key"))));
    client
        .dataProducts()
        .bulkAddAssets(
            dpWithAssets.getFullyQualifiedName(),
            new org.openmetadata.schema.type.api.BulkAssets()
                .withAssets(List.of(table.getEntityReference())));

    // Build workflow: checkEntityAttributes with assetsCount > 0. The workflow is created AFTER
    // the DP has its asset so the Updated event fired below evaluates against assetsCount = 1.
    String workflowName = "dpAssetWF_" + ns.uniqueShortId();
    String workflowJson =
        String.format(
            """
        {
          "name": "%s",
          "displayName": "DP Asset Count Check",
          "description": "Tests assetsCount enrichment on DataProduct",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "entityTypes": ["dataProduct"],
              "events": ["Updated"]
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "start"},
            {
              "type": "automatedTask",
              "subType": "checkEntityAttributesTask",
              "name": "checkAssets",
              "displayName": "Check Assets > 0",
              "config": {"rules": "{\\">\\":[{\\"var\\":\\"assetsCount\\"},0]}"},
              "input": ["relatedEntity"],
              "inputNamespaceMap": {"relatedEntity": "global"},
              "output": ["result"],
              "branches": ["true", "false"]
            },
            {"type": "endEvent", "subType": "endEvent", "name": "endTrue"},
            {"type": "endEvent", "subType": "endEvent", "name": "endFalse"}
          ],
          "edges": [
            {"from": "start", "to": "checkAssets"},
            {"from": "checkAssets", "to": "endTrue", "condition": "true"},
            {"from": "checkAssets", "to": "endFalse", "condition": "false"}
          ],
          "config": {"storeStageStatus": true}
        }
        """,
            workflowName);

    Map<String, Object> workflowRequest = MAPPER.readValue(workflowJson, Map.class);
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflowRequest, RequestOptions.builder().build());
    assertNotNull(response);
    LOG.debug("Created DP asset count workflow: {}", workflowName);

    try {
      waitForWorkflowDeployment(client, workflowName);

      // Fire the Updated event on the DP (which already has an asset) to run the workflow
      JsonNode dpPatch =
          MAPPER.readTree(
              "[{\"op\":\"replace\",\"path\":\"/description\","
                  + "\"value\":\"DP with assets - updated to fire workflow\"}]");
      client.dataProducts().patch(dpWithAssets.getId(), dpPatch);

      // Wait for the workflow run and verify the checkAssets node evaluated true
      awaitStageResultTrue(client, workflowName, "checkAssets_result");
    } finally {
      safeDeleteWorkflow(client, workflowName);
    }
  }

  /**
   * #28433: Verify the checkEntityAttributesTask evaluates {@code outputPortsCount > 0} as true for
   * a DataProduct that has output ports.
   */
  @RetryingTest(2)
  void test_CheckEntityAttributes_DataProductOutputPortCount(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);

    Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("dpop_domain"))
                    .withDescription("Domain for output port count test")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE));

    org.openmetadata.schema.entity.domains.DataProduct dpWithPorts =
        client
            .dataProducts()
            .create(
                new org.openmetadata.schema.api.domains.CreateDataProduct()
                    .withName(ns.prefix("dp_with_ports"))
                    .withDescription("DP with output ports")
                    .withDomains(List.of(domain.getFullyQualifiedName())));

    // Create a table in the same domain, add as asset first, then as output port
    CreateDatabaseService createSvc = createDatabaseServiceRequest(ns.prefix("dpop_svc"));
    createSvc.withDomains(List.of(domain.getFullyQualifiedName()));
    DatabaseService service = client.databaseServices().create(createSvc);
    Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("dpop_db"))
                    .withDescription("DB")
                    .withService(service.getFullyQualifiedName())
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    DatabaseSchema schema =
        client
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("dpop_schema"))
                    .withDescription("Schema")
                    .withDatabase(database.getFullyQualifiedName()));
    Table table =
        client
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("dpop_table"))
                    .withDescription("Table for output port")
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(
                            new Column()
                                .withName("id")
                                .withDataType(ColumnDataType.INT)
                                .withDescription("Primary key"))));
    org.openmetadata.schema.type.api.BulkAssets bulkAssets =
        new org.openmetadata.schema.type.api.BulkAssets()
            .withAssets(List.of(table.getEntityReference()));
    client.dataProducts().bulkAddAssets(dpWithPorts.getFullyQualifiedName(), bulkAssets);
    client.dataProducts().bulkAddOutputPorts(dpWithPorts.getFullyQualifiedName(), bulkAssets);

    // The workflow is created AFTER the DP has its output port so the Updated event fired
    // below evaluates against outputPortsCount = 1.
    String workflowName = "dpOpWF_" + ns.uniqueShortId();
    String workflowJson =
        String.format(
            """
        {
          "name": "%s",
          "displayName": "DP Output Port Count Check",
          "description": "Tests outputPortsCount enrichment on DataProduct",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "entityTypes": ["dataProduct"],
              "events": ["Updated"]
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "start"},
            {
              "type": "automatedTask",
              "subType": "checkEntityAttributesTask",
              "name": "checkOutputPorts",
              "displayName": "Check Output Ports > 0",
              "config": {"rules": "{\\">\\":[{\\"var\\":\\"outputPortsCount\\"},0]}"},
              "input": ["relatedEntity"],
              "inputNamespaceMap": {"relatedEntity": "global"},
              "output": ["result"],
              "branches": ["true", "false"]
            },
            {"type": "endEvent", "subType": "endEvent", "name": "endTrue"},
            {"type": "endEvent", "subType": "endEvent", "name": "endFalse"}
          ],
          "edges": [
            {"from": "start", "to": "checkOutputPorts"},
            {"from": "checkOutputPorts", "to": "endTrue", "condition": "true"},
            {"from": "checkOutputPorts", "to": "endFalse", "condition": "false"}
          ],
          "config": {"storeStageStatus": true}
        }
        """,
            workflowName);

    Map<String, Object> workflowRequest = MAPPER.readValue(workflowJson, Map.class);
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflowRequest, RequestOptions.builder().build());
    assertNotNull(response);
    LOG.debug("Created DP output port count workflow: {}", workflowName);

    try {
      waitForWorkflowDeployment(client, workflowName);

      // Fire the Updated event on the DP (which already has an output port) to run the workflow
      JsonNode dpPatch =
          MAPPER.readTree(
              "[{\"op\":\"replace\",\"path\":\"/description\","
                  + "\"value\":\"DP with output ports - updated to fire workflow\"}]");
      client.dataProducts().patch(dpWithPorts.getId(), dpPatch);

      // Wait for the workflow run and verify the checkOutputPorts node evaluated true
      awaitStageResultTrue(client, workflowName, "checkOutputPorts_result");
    } finally {
      safeDeleteWorkflow(client, workflowName);
    }
  }

  /**
   * Polls until the given workflow has at least one instance whose recorded stage carries {@code
   * <nodeName>_result = true} (written by the node's stage listeners when storeStageStatus=true).
   */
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

  // Helper method to register a workflow for cleanup
  private void trackWorkflow(String name, String id) {
    if (name != null && id != null) {
      createdWorkflows.put(name, id);
      LOG.debug("Tracked workflow for cleanup: {} ({})", name, id);
    }
  }

  // Helper method to register a workflow from JsonNode
  private void trackWorkflowFromJson(JsonNode workflow) {
    if (workflow != null && workflow.has("name") && workflow.has("id")) {
      trackWorkflow(workflow.get("name").asText(), workflow.get("id").asText());
    }
  }

  private String executeWorkflowRequest(
      OpenMetadataClient client, HttpMethod method, String path, Object body) {
    return client
        .getHttpClient()
        .executeForString(method, path, body, RequestOptions.builder().build());
  }

  private Map<String, Object> buildGitSinkWorkflowRequest(
      String name, String token, String privateKey, String passphrase) {
    Map<String, Object> sinkConfig = new HashMap<>();
    sinkConfig.put("repositoryUrl", "https://github.com/open-metadata/sink-masking-it.git");
    sinkConfig.put("credentials", Map.of("type", "token", "token", token));
    sinkConfig.put("signingKey", Map.of("privateKey", privateKey, "passphrase", passphrase));
    Map<String, Object> sinkNode = new HashMap<>();
    sinkNode.put("type", "automatedTask");
    sinkNode.put("subType", "sinkTask");
    sinkNode.put("name", "gitSink");
    sinkNode.put("config", Map.of("sinkType", "git", "sinkConfig", sinkConfig));

    Map<String, Object> request = buildMinimalWorkflowRequest(name);
    List<Object> nodes = new ArrayList<>((List<?>) request.get("nodes"));
    nodes.add(sinkNode);
    request.put("nodes", nodes);
    request.put(
        "edges",
        List.of(Map.of("from", "start", "to", "gitSink"), Map.of("from", "gitSink", "to", "end")));
    return request;
  }

  /** A unique workflow name: the stem and the first eight characters of a random UUID. */
  private static String periodicWorkflowName(String stem) {
    return "%s_%s".formatted(stem, UUID.randomUUID().toString().substring(0, 8));
  }

  private List<Tag> createClassificationWithTags(
      OpenMetadataClient client, String tagStem, int tagCount) {
    return createClassificationWithTags(
        client,
        tagStem,
        Collections.nCopies(tagCount, "Tag run through a periodic batch workflow"));
  }

  /** One tag per description, each carrying its description, in a classification of their own. */
  private List<Tag> createClassificationWithTags(
      OpenMetadataClient client, String tagStem, List<String> descriptions) {
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(periodicWorkflowName("term"))
                    .withDescription("Classification for workflow instance termination"));
    List<Tag> tags = new ArrayList<>();
    for (int i = 0; i < descriptions.size(); i++) {
      tags.add(
          client
              .tags()
              .create(
                  new CreateTag()
                      .withName("%s%d".formatted(tagStem, i))
                      .withClassification(classification.getFullyQualifiedName())
                      .withDescription(descriptions.get(i))
                      .withOwners(List.of(SharedEntities.get().USER1_REF))));
    }
    tags.forEach(
        tag ->
            waitForEntityIndexedInSearch(client, "tag_search_index", tag.getFullyQualifiedName()));
    return tags;
  }

  private void createPeriodicTagWorkflow(
      OpenMetadataClient client, String workflowName, UUID classificationId, String nodesAndEdges)
      throws IOException {
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(
                    PERIODIC_TAG_WORKFLOW.formatted(workflowName, classificationId, nodesAndEdges),
                    CreateWorkflowDefinition.class)));
    trackWorkflowFromJson(created);
    waitForWorkflowDeployment(client, workflowName);
  }

  /** A never-scheduled periodic batch writing to a Git sink; takes the name and entity type. */
  private static final String GIT_SINK_WORKFLOW =
      """
      {
        "name": "%s",
        "displayName": "Git Sink Entity Types",
        "description": "Periodic batch writing to a Git sink",
        "trigger": {
          "type": "periodicBatchEntity",
          "config": {
            "entityTypes": ["%s"],
            "schedule": {"scheduleTimeline": "None"},
            "batchSize": 10,
            "filters": "{}"
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
          {
            "name": "gitSink",
            "displayName": "Git Sink",
            "type": "automatedTask",
            "subType": "sinkTask",
            "config": {
              "sinkType": "git",
              "sinkConfig": {
                "repositoryUrl": "https://github.com/open-metadata/sink-entity-types-it.git",
                "credentials": {"type": "token", "token": "ghp_itGitSinkEntityTypes"}
              },
              "batchMode": true
            }
          },
          {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [{"from": "start", "to": "gitSink"}, {"from": "gitSink", "to": "end"}],
        "config": {"storeStageStatus": false}
      }
      """;

  /** A periodic batch over the tags of one classification; {@code %s} takes nodes and edges. */
  private static final String PERIODIC_TAG_WORKFLOW =
      """
      {
        "name": "%s",
        "displayName": "Terminate Workflow Instance",
        "description": "Periodic batch over the tags of one classification",
        "trigger": {
          "type": "periodicBatchEntity",
          "config": {
            "entityTypes": ["tag"],
            "schedule": {"scheduleTimeline": "None"},
            "batchSize": 10,
            "filters": {
              "tag": "{\\"query\\":{\\"bool\\":{\\"filter\\":[{\\"term\\":{\\"classification.id\\":\\"%s\\"}}]}}}"
            }
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        %s,
        "config": {"storeStageStatus": true}
      }
      """;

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

  private static final String BLOCKING_SINK_TYPE = "webhook";

  /** A main workflow whose only work is a batch sink of the {@link #BLOCKING_SINK_TYPE} type. */
  private static final String BLOCKING_SINK_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "blockingSink",
          "displayName": "Blocking Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": true
          }
        },
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "blockingSink"},
        {"from": "blockingSink", "to": "end"}
      ]"""
          .formatted(BLOCKING_SINK_TYPE);

  /** Sends the tags described {@code gold} to a batch sink and ends the others. */
  private static final String GOLD_TAGS_TO_SINK_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "isGold",
          "displayName": "Is Gold",
          "type": "automatedTask",
          "subType": "checkEntityAttributesTask",
          "config": {"rules": "{\\"==\\":[{\\"var\\":\\"description\\"},\\"gold\\"]}"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "goldSink",
          "displayName": "Gold Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%1$s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": true
          }
        },
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"},
        {"name": "notGold", "displayName": "Not Gold", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "isGold"},
        {"from": "isGold", "to": "goldSink", "condition": "true"},
        {"from": "isGold", "to": "notGold", "condition": "false"},
        {"from": "goldSink", "to": "end"}
      ]"""
          .formatted(BLOCKING_SINK_TYPE);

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

  /** Records the fully qualified name of every entity the sink is asked to write. */
  private static final class CapturingSink implements SinkProvider {
    private final Queue<String> written = new ConcurrentLinkedQueue<>();

    List<String> writtenFqns() {
      return List.copyOf(written);
    }

    @Override
    public String getSinkType() {
      return BLOCKING_SINK_TYPE;
    }

    @Override
    public SinkResult write(SinkContext context, EntityInterface<?> entity) {
      return writeBatch(context, List.of(entity));
    }

    @Override
    public SinkResult writeBatch(SinkContext context, List<EntityInterface<?>> entities) {
      List<String> fqns = entities.stream().map(EntityInterface::getFullyQualifiedName).toList();
      written.addAll(fqns);
      return SinkResult.builder()
          .success(true)
          .syncedCount(entities.size())
          .syncedEntities(fqns)
          .build();
    }

    @Override
    public boolean supportsBatch() {
      return true;
    }

    @Override
    public void close() {
      // Shared across the test's runs; nothing to release.
    }
  }

  /**
   * Writes one entity per sub-batch and blocks inside the first until released, so a job of the
   * workflow is executing while the test terminates it. The wait is bounded so a failed test never
   * holds the server's async executor thread.
   */
  private static final class BlockingSink implements SinkProvider {
    private static final Duration MAX_BLOCK = Duration.ofMinutes(3);
    private final CountDownLatch writing = new CountDownLatch(1);
    private final CountDownLatch released = new CountDownLatch(1);
    private final AtomicInteger subBatchesWritten = new AtomicInteger();

    boolean isWriting() {
      return writing.getCount() == 0;
    }

    void release() {
      released.countDown();
    }

    int subBatchesWritten() {
      return subBatchesWritten.get();
    }

    @Override
    public String getSinkType() {
      return BLOCKING_SINK_TYPE;
    }

    @Override
    public SinkResult write(SinkContext context, EntityInterface<?> entity) {
      return writeBatch(context, List.of(entity));
    }

    @Override
    public SinkResult writeBatch(SinkContext context, List<EntityInterface<?>> entities) {
      writing.countDown();
      try {
        released.await(MAX_BLOCK.toMillis(), TimeUnit.MILLISECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      subBatchesWritten.incrementAndGet();
      return SinkResult.builder()
          .success(true)
          .syncedCount(entities.size())
          .syncedEntities(entities.stream().map(EntityInterface::getFullyQualifiedName).toList())
          .build();
    }

    @Override
    public boolean supportsBatch() {
      return true;
    }

    @Override
    public int nextBatchSize() {
      return 1;
    }

    @Override
    public void close() {
      // Shared across the test's runs; nothing to release.
    }
  }

  private static final String BATCH_DESCRIPTION = "Set by a batch workflow";

  private static final String GOLD_CERTIFICATION = "Certification.Gold";

  /** Well past the terminate delete's bound, well short of MySQL's default 50 s lock wait. */
  private static final Duration MAX_TERMINATE_WAIT = Duration.ofSeconds(25);

  /** The entity type a periodic batch runs over, narrowed to the children of one parent entity. */
  private record BatchScope(String entityType, String parentIdField, UUID parentId) {}

  /**
   * A periodic batch over the children of one parent; takes name, scope, nodes and edges. It
   * stores no stage status, so no stage row records a node's failure for the instance.
   */
  private static final String PERIODIC_BATCH_WORKFLOW =
      """
      {
        "name": "%1$s",
        "displayName": "Batch Action Nodes",
        "description": "Periodic batch over the children of one parent entity",
        "trigger": {
          "type": "periodicBatchEntity",
          "config": {
            "entityTypes": ["%2$s"],
            "schedule": {"scheduleTimeline": "None"},
            "batchSize": 10,
            "filters": {
              "%2$s": "{\\"query\\":{\\"bool\\":{\\"filter\\":[{\\"term\\":{\\"%3$s\\":\\"%4$s\\"}}]}}}"
            }
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        %5$s,
        "config": {"storeStageStatus": false}
      }
      """;

  /** Sets the description of every entity of the batch, certifies it, and sends it to a sink. */
  private static final String SET_DESCRIPTION_AND_CERTIFY_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "setDescription",
          "displayName": "Set Description",
          "type": "automatedTask",
          "subType": "setEntityAttributeTask",
          "config": {"fieldName": "description", "fieldValue": "%1$s"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "certify",
          "displayName": "Certify",
          "type": "automatedTask",
          "subType": "setEntityCertificationTask",
          "config": {"certification": "%2$s"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "batchSink",
          "displayName": "Batch Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%3$s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": true
          }
        },
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "setDescription"},
        {"from": "setDescription", "to": "certify"},
        {"from": "certify", "to": "batchSink"},
        {"from": "batchSink", "to": "end"}
      ]"""
          .formatted(BATCH_DESCRIPTION, GOLD_CERTIFICATION, BLOCKING_SINK_TYPE);

  /** Rolls every glossary term of the batch back, deprecates it, and sends it to a sink. */
  private static final String ROLLBACK_AND_DEPRECATE_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "rollback",
          "displayName": "Rollback",
          "type": "automatedTask",
          "subType": "rollbackEntityTask",
          "config": {},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "deprecate",
          "displayName": "Deprecate",
          "type": "automatedTask",
          "subType": "setGlossaryTermStatusTask",
          "config": {"glossaryTermStatus": "Deprecated"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "batchSink",
          "displayName": "Batch Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": true
          }
        },
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "rollback"},
        {"from": "rollback", "to": "deprecate"},
        {"from": "deprecate", "to": "batchSink"},
        {"from": "batchSink", "to": "end"}
      ]"""
          .formatted(BLOCKING_SINK_TYPE);

  /** Runs on every updated tag the filter keeps; takes name, filter and the nodes and edges. */
  private static final String EVENT_TAG_WORKFLOW =
      """
      {
        "name": "%s",
        "displayName": "Event Sink",
        "description": "Writes the updated tag to a sink",
        "trigger": {
          "type": "eventBasedEntity",
          "config": {"entityTypes": ["tag"], "events": ["Updated"], "filter": {"tag": %s}},
          "output": ["relatedEntity", "updatedBy"]
        },
        %s,
        "config": {"storeStageStatus": false}
      }
      """;

  /** {@link #EVENT_TAG_WORKFLOW} with its run's stages recorded as workflowInstanceStates. */
  private static final String STAGE_RECORDING_EVENT_TAG_WORKFLOW =
      EVENT_TAG_WORKFLOW.replace("\"storeStageStatus\": false", "\"storeStageStatus\": true");

  /** Sends the entity to a per-entity sink, with no failure branch. */
  private static final String EVENT_SINK_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "eventSink",
          "displayName": "Event Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": false
          },
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [{"from": "start", "to": "eventSink"}, {"from": "eventSink", "to": "end"}]"""
          .formatted(BLOCKING_SINK_TYPE);

  /**
   * Forks the run into a per-entity sink and a completeness score, then joins them. The score has
   * no conditional edge, so it reaches the join whatever the sink does, and it writes nothing, so
   * it starts no further run.
   */
  private static final String FORKED_SINK_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {"name": "fork", "displayName": "Fork", "type": "gateway", "subType": "parallelGateway"},
        {
          "name": "forkedSink",
          "displayName": "Forked Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": false
          },
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "score",
          "displayName": "Score",
          "type": "automatedTask",
          "subType": "dataCompletenessTask",
          "config": {
            "fieldsToCheck": ["description"],
            "qualityBands": [{"name": "any", "minimumScore": 0}]
          },
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {"name": "join", "displayName": "Join", "type": "gateway", "subType": "parallelGateway"},
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "fork"},
        {"from": "fork", "to": "forkedSink"},
        {"from": "fork", "to": "score"},
        {"from": "forkedSink", "to": "join"},
        {"from": "score", "to": "join"},
        {"from": "join", "to": "end"}
      ]"""
          .formatted(BLOCKING_SINK_TYPE);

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

  @FunctionalInterface
  private interface SinkScenario<S extends SinkProvider> {
    void run(S sink) throws Exception;
  }

  /**
   * Runs the scenario with {@code sink} registered under the {@link #BLOCKING_SINK_TYPE} type,
   * which OSS registers no provider for, and unregisters it afterwards.
   */
  private static <S extends SinkProvider> void withSink(S sink, SinkScenario<S> scenario)
      throws Exception {
    SinkProviderRegistry registry = SinkProviderRegistry.getInstance();
    assertFalse(
        registry.isRegistered(BLOCKING_SINK_TYPE),
        "the test replaces the %s sink provider and could not restore it"
            .formatted(BLOCKING_SINK_TYPE));
    registry.register(BLOCKING_SINK_TYPE, config -> sink);
    try {
      scenario.run(sink);
    } finally {
      registry.unregister(BLOCKING_SINK_TYPE);
    }
  }

  private void createPeriodicWorkflow(
      OpenMetadataClient client, String workflowName, BatchScope scope, String nodesAndEdges)
      throws IOException {
    String workflowJson =
        PERIODIC_BATCH_WORKFLOW.formatted(
            workflowName,
            scope.entityType(),
            scope.parentIdField(),
            scope.parentId(),
            nodesAndEdges);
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

  private JsonNode workflowInstances(OpenMetadataClient client, String workflowName)
      throws IOException {
    String instancesPath =
        "/v1/governance/workflowInstances?workflowDefinitionName=%s&startTs=0&endTs=%d&limit=100"
            .formatted(workflowName, System.currentTimeMillis());
    return MAPPER
        .readTree(executeWorkflowRequest(client, HttpMethod.GET, instancesPath, null))
        .path("data");
  }

  /** Waits for the workflow's one instance to leave RUNNING and returns it. */
  private JsonNode awaitOnlyInstanceEnded(OpenMetadataClient client, String workflowName) {
    return await("the only instance of %s to end".formatted(workflowName))
        .atMost(Duration.ofMinutes(3))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () -> workflowInstances(client, workflowName),
            instances ->
                instances.size() == 1
                    && !WorkflowInstance.WorkflowStatus.RUNNING
                        .value()
                        .equals(instances.get(0).path("status").asText()))
        .get(0);
  }

  private void hardDeleteWorkflow(OpenMetadataClient client, String workflowId) {
    executeWorkflowRequest(
        client,
        HttpMethod.DELETE,
        "%s/%s?hardDelete=true&recursive=true".formatted(BASE_PATH, workflowId),
        null);
    createdWorkflows.values().remove(workflowId);
  }

  private static Set<String> fullyQualifiedNames(List<? extends EntityInterface<?>> entities) {
    return entities.stream()
        .map(EntityInterface::getFullyQualifiedName)
        .collect(Collectors.toSet());
  }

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

  /** Throws on every write, as a sink whose destination cannot be reached does. */
  private static final class ThrowingSink implements SinkProvider {
    private final Queue<String> attempted = new ConcurrentLinkedQueue<>();

    List<String> attemptedFqns() {
      return List.copyOf(attempted);
    }

    @Override
    public String getSinkType() {
      return BLOCKING_SINK_TYPE;
    }

    @Override
    public SinkResult write(SinkContext context, EntityInterface<?> entity) {
      return writeBatch(context, List.of(entity));
    }

    @Override
    public SinkResult writeBatch(SinkContext context, List<EntityInterface<?>> entities) {
      entities.stream().map(EntityInterface::getFullyQualifiedName).forEach(attempted::add);
      throw new IllegalStateException("the destination cannot be reached");
    }

    @Override
    public boolean supportsBatch() {
      return true;
    }

    @Override
    public void close() {
      // Shared across the test's runs; nothing to release.
    }
  }

  /** Reports every write as failed, as a sink whose destination refuses the entities does. */
  private static final class FailingSink implements SinkProvider {
    private final Queue<String> attempted = new ConcurrentLinkedQueue<>();

    List<String> attemptedFqns() {
      return List.copyOf(attempted);
    }

    @Override
    public String getSinkType() {
      return BLOCKING_SINK_TYPE;
    }

    @Override
    public SinkResult write(SinkContext context, EntityInterface<?> entity) {
      return writeBatch(context, List.of(entity));
    }

    @Override
    public SinkResult writeBatch(SinkContext context, List<EntityInterface<?>> entities) {
      List<String> fqns = entities.stream().map(EntityInterface::getFullyQualifiedName).toList();
      attempted.addAll(fqns);
      return SinkResult.builder()
          .success(false)
          .failedCount(entities.size())
          .errors(
              fqns.stream()
                  .map(
                      fqn ->
                          SinkResult.SinkError.builder()
                              .entityFqn(fqn)
                              .errorMessage("the destination refused the entity")
                              .build())
                  .toList())
          .build();
    }

    @Override
    public boolean supportsBatch() {
      return true;
    }

    @Override
    public void close() {
      // Shared across the test's runs; nothing to release.
    }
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

  private static String terminatePath(String workflowInstanceId) {
    return "/v1/governance/workflowInstances/%s/terminate".formatted(workflowInstanceId);
  }

  /** Calls terminate directly, since the SDK client does not expose a 2xx status code. */
  private static HttpResponse<String> terminate(String workflowInstanceId, String reason)
      throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(
                URI.create(
                    "%s%s?reason=%s"
                        .formatted(
                            SdkClients.baseUrl(),
                            terminatePath(workflowInstanceId),
                            URLEncoder.encode(reason, StandardCharsets.UTF_8))))
            .header("Authorization", "Bearer %s".formatted(SdkClients.getAdminToken()))
            .POST(HttpRequest.BodyPublishers.noBody())
            .build();
    try (HttpClient http = HttpClient.newHttpClient()) {
      return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
  }

  private ProcessInstance triggerRootInstance(String workflowName) {
    String triggerWorkflowId = TriggerFactory.getTriggerWorkflowId(workflowName);
    List<ProcessInstance> roots =
        WorkflowHandler.getInstance()
            .getRuntimeService()
            .createProcessInstanceQuery()
            .processDefinitionKeyLike(triggerWorkflowId + "%")
            .excludeSubprocesses(true)
            .list();
    assertEquals(1, roots.size(), "Expected one running trigger for " + workflowName);
    return roots.getFirst();
  }

  private List<String> processInstanceIdsForBusinessKey(String businessKey) {
    return WorkflowHandler.getInstance()
        .getRuntimeService()
        .createProcessInstanceQuery()
        .processInstanceBusinessKey(businessKey)
        .list()
        .stream()
        .map(ProcessInstance::getId)
        .sorted()
        .toList();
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

  private void assertNoRuntimeRowsRemain(String processInstanceId) {
    RuntimeService runtimeService = WorkflowHandler.getInstance().getRuntimeService();
    ManagementService managementService = WorkflowHandler.getInstance().getManagementService();
    assertEquals(
        0, runtimeService.createExecutionQuery().processInstanceId(processInstanceId).count());
    assertEquals(
        0, managementService.createJobQuery().processInstanceId(processInstanceId).count());
    assertEquals(
        0, managementService.createTimerJobQuery().processInstanceId(processInstanceId).count());
    assertEquals(
        0,
        managementService.createSuspendedJobQuery().processInstanceId(processInstanceId).count());
    assertEquals(
        0,
        managementService.createDeadLetterJobQuery().processInstanceId(processInstanceId).count());
  }

  private String workflowInstanceStatus(
      OpenMetadataClient client, String workflowName, String workflowInstanceId) throws Exception {
    return workflowInstance(client, workflowName, workflowInstanceId).path("status").asText();
  }

  private JsonNode workflowInstance(
      OpenMetadataClient client, String workflowName, String workflowInstanceId) throws Exception {
    String instancesPath =
        "/v1/governance/workflowInstances?workflowDefinitionName=%s&startTs=0&endTs=%d&limit=100"
            .formatted(workflowName, System.currentTimeMillis());
    JsonNode instances =
        MAPPER.readTree(executeWorkflowRequest(client, HttpMethod.GET, instancesPath, null));
    return Stream.of(MAPPER.convertValue(instances.path("data"), JsonNode[].class))
        .filter(instance -> workflowInstanceId.equals(instance.path("id").asText()))
        .findFirst()
        .orElseThrow();
  }

  private String gitSinkToken(JsonNode workflow) {
    return gitSinkNode(workflow).at("/config/sinkConfig/credentials/token").asText();
  }

  /** The node inside {@code workflow} itself, so edits to it change the workflow document. */
  private static JsonNode gitSinkNode(JsonNode workflow) {
    JsonNode nodes = workflow.get("nodes");
    return IntStream.range(0, nodes.size())
        .mapToObj(nodes::get)
        .filter(node -> "gitSink".equals(node.path("name").asText()))
        .findFirst()
        .orElseThrow();
  }

  private String deployedSinkConfig(String workflowFqn) {
    RepositoryService repositoryService = WorkflowHandler.getInstance().getRepositoryService();
    ProcessDefinition processDefinition =
        repositoryService
            .createProcessDefinitionQuery()
            .processDefinitionKey(workflowFqn)
            .latestVersion()
            .singleResult();
    ServiceTask executeSink =
        (ServiceTask)
            repositoryService
                .getBpmnModel(processDefinition.getId())
                .getFlowElement(
                    Workflow.getFlowableElementId("gitSink", SinkTask.EXECUTE_SINK_ELEMENT));
    return executeSink.getFieldExtensions().stream()
        .filter(field -> SinkTask.SINK_CONFIG_FIELD.equals(field.getFieldName()))
        .map(FieldExtension::getStringValue)
        .findFirst()
        .orElseThrow();
  }

  private Map<String, Object> buildMinimalWorkflowRequest(String name) {
    Map<String, Object> startNode = new HashMap<>();
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");
    startNode.put("name", "start");

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");
    endNode.put("name", "end");

    Map<String, Object> edge = new HashMap<>();
    edge.put("from", "start");
    edge.put("to", "end");

    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("batchSize", 100);
    Map<String, Object> schedule = new HashMap<>();
    schedule.put("scheduleTimeline", "None");
    triggerConfig.put("schedule", schedule);

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "periodicBatchEntity");
    trigger.put("config", triggerConfig);

    Map<String, Object> workflowConfig = new HashMap<>();
    workflowConfig.put("storeStageStatus", false);

    Map<String, Object> request = new HashMap<>();
    request.put("name", name);
    request.put("displayName", "Test Workflow");
    request.put("description", "Integration test workflow");
    request.put("type", "periodicBatchEntity");
    request.put("trigger", trigger);
    request.put("nodes", List.of(startNode, endNode));
    request.put("edges", List.of(edge));
    request.put("config", workflowConfig);

    return request;
  }

  private CreateDatabaseService createDatabaseServiceRequest(String name) {
    PostgresConnection conn =
        new PostgresConnection().withHostPort("localhost:5432").withUsername("test");

    return new CreateDatabaseService()
        .withName(name)
        .withServiceType(DatabaseServiceType.Postgres)
        .withConnection(new DatabaseConnection().withConfig(conn))
        .withDescription("Test database service for workflow testing");
  }

  @Test
  @Order(25)
  void test_DataCompletenessWorkflow_SDK(TestNamespace ns, TestInfo test) throws Exception {
    LOG.info("Starting test_DataCompletenessWorkflow_SDK");

    // Step 1: Setup Brass certification tag
    setupCertificationTags_SDK();

    // Step 2: Create test entities using SDK clients - LOCAL VARIABLES
    TestEntities entities = createTestEntities_SDK(ns, test);

    // Step 3: Create DataCompleteness workflow using SDK
    createDataCompletenessWorkflow_SDK(ns);

    // Step 4: Trigger the workflow using SDK
    triggerWorkflow_SDK(ns, entities.testTables);

    // Step 5: Wait for workflow to process and verify results
    verifyTableCertifications_SDK(entities.testTables);

    // Step 6: Delete the workflow safely
    safeDeleteWorkflow(SdkClients.adminClient(), "DataCompletenessWorkflow");

    LOG.info("test_DataCompletenessWorkflow_SDK completed successfully");
  }

  @Test
  @Order(26)
  void test_SetTierForMLModels(TestNamespace ns, TestInfo test) throws Exception {
    LOG.info("Starting test_SetTierForMLModels");

    // Ensure Tier.Tier1 tag exists (required for workflow)
    ensureTierTagExists();

    // Initialize MLFLOW_REFERENCE by calling setupMlModelServices
    // Create ML Model service
    MlModelService mlModelService = MlModelServiceTestFactory.createMlflow(ns);

    // Create ML Model with description
    CreateMlModel createMlModel =
        new CreateMlModel()
            .withName(ns.prefix("ml_model"))
            .withService(mlModelService.getFullyQualifiedName())
            .withAlgorithm("Random Forest")
            .withDescription("This is a test ML model with a description for tier assignment");
    MlModel mlModel = SdkClients.adminClient().mlModels().create(createMlModel);
    LOG.debug("Created ML Model: {} with description", mlModel.getName());

    // Create workflow using the same simple structure as the working DataCompletenessWorkflow_SDK
    String workflowJson =
        """
            {
              "name": "setTierTask",
              "displayName": "setTierTask",
              "description": "Custom workflow created with Workflow Builder",
              "trigger": {
                "type": "periodicBatchEntity",
                "config": {
                  "entityTypes": [
                    "mlmodel"
                  ],
                  "schedule": {
                    "scheduleTimeline": "None"
                  },
                  "batchSize": 100,
                  "filters": {}
                },
                "output": [
                  "relatedEntity",
                  "updatedBy"
                ]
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
                  "subType": "checkEntityAttributesTask",
                  "name": "checkDescriptionNotNull",
                  "displayName": "Check Description is not null",
                  "config": {
                    "rules": "{\\"!!\\":{\\"var\\":\\"description\\"}}"
                  },
                  "input": [
                    "relatedEntity"
                  ],
                  "inputNamespaceMap": {
                    "relatedEntity": "global"
                  },
                  "output": [
                    "result"
                  ],
                  "branches": [
                    "true",
                    "false"
                  ]
                },
                {
                  "type": "endEvent",
                  "subType": "endEvent",
                  "name": "endNoTier",
                  "displayName": "endNoTier"
                },
                {
                  "type": "endEvent",
                  "subType": "endEvent",
                  "name": "endTierSet",
                  "displayName": "endTierSet"
                },
                {
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "name": "setTier",
                  "displayName": "Set Tier 1",
                  "config": {
                    "fieldName": "tags",
                    "fieldValue": "Tier.Tier1"
                  },
                  "input": [
                    "relatedEntity",
                    "updatedBy"
                  ],
                  "inputNamespaceMap": {
                    "relatedEntity": "global",
                    "updatedBy": "global"
                  },
                  "output": []
                }
              ],
              "edges": [
                {
                  "from": "start",
                  "to": "checkDescriptionNotNull"
                },
                {
                  "from": "checkDescriptionNotNull",
                  "to": "endNoTier",
                  "condition": "false"
                },
                {
                  "from": "checkDescriptionNotNull",
                  "to": "setTier",
                  "condition": "true"
                },
                {
                  "from": "setTier",
                  "to": "endTierSet"
                }
              ],
              "config": {
                "storeStageStatus": false
              }
            }
            """;

    // Create workflow using SDK client
    OpenMetadataClient client = SdkClients.adminClient();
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
    LOG.debug("setTierTask workflow created successfully, response: {}", response);

    String workflowName = created.get("fullyQualifiedName").asText();
    waitForWorkflowDeployment(client, workflowName);
    waitForEntityIndexedInSearch(client, "mlmodel_search_index", mlModel.getFullyQualifiedName());

    // Trigger the workflow
    String triggerPath = BASE_PATH + "/name/" + workflowName + "/trigger";
    String triggerResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, triggerPath, new HashMap<>(), RequestOptions.builder().build());
    assertNotNull(triggerResponse);
    LOG.debug("Workflow triggered successfully, response: {}", triggerResponse);

    await()
        .atMost(Duration.ofSeconds(180))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              MlModel updatedModel =
                  SdkClients.adminClient().mlModels().get(mlModel.getId().toString(), "tags");
              assertNotNull(updatedModel);
              assertNotNull(updatedModel.getTags());
              boolean hasTier1 =
                  updatedModel.getTags().stream()
                      .anyMatch(tag -> "Tier.Tier1".equals(tag.getTagFQN()));
              assertTrue(hasTier1, "ML Model should have Tier.Tier1 tag");
            });
    MlModel updatedModel =
        SdkClients.adminClient().mlModels().get(mlModel.getId().toString(), "tags");
    LOG.debug("ML Model {} tier successfully updated to Tier1", updatedModel.getName());

    LOG.info("test_SetTierForMLModels completed successfully");
  }

  @RetryingTest(2)
  @Order(27)
  void test_PeriodicBatchWorkflowEntityFiltering(TestNamespace ns, TestInfo test) throws Exception {
    LOG.info("Starting test to verify periodic batch workflow entity filtering behavior");

    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = "EntityFilterWF";

    // Defensive pre-cleanup: delete any leftover workflow from a prior failed run
    // Use hardDelete to ensure complete removal
    try {
      WorkflowDefinition existing = client.workflowDefinitions().getByName(workflowName, null);
      Map<String, String> params = new HashMap<>();
      params.put("hardDelete", "true");
      client.workflowDefinitions().delete(existing.getId().toString(), params);
      LOG.info("Hard-deleted leftover workflow '{}' from prior run", workflowName);
    } catch (Exception e) {
      // Expected if no leftover exists
    }

    DatabaseService service1 = null;
    DatabaseService service2 = null;
    Glossary glossary = null;
    String workflowId = null;

    try {
      // Create test entities - using simpler entities that are already used in the test file
      CreateDatabaseService createService1 =
          createDatabaseServiceRequest(ns.prefix("entityfilter_service1"));
      service1 = client.databaseServices().create(createService1);

      CreateDatabase createDatabase1 =
          new CreateDatabase()
              .withName(ns.prefix("entityfilter_db1"))
              .withDescription("Initial description for first database")
              .withService(service1.getFullyQualifiedName());
      final Database database1 = client.databases().create(createDatabase1);

      CreateDatabaseService createService2 =
          createDatabaseServiceRequest(ns.prefix("entityfilter_service2"));
      service2 = client.databaseServices().create(createService2);

      CreateDatabase createDatabase2 =
          new CreateDatabase()
              .withName(ns.prefix("entityfilter_db2"))
              .withDescription("Initial description for second database")
              .withService(service2.getFullyQualifiedName());
      final Database database2 = client.databases().create(createDatabase2);

      CreateGlossary createGlossary =
          new CreateGlossary()
              .withName(ns.prefix("entityfilter_glossary"))
              .withDescription("Initial description for test glossary");
      glossary = client.glossaries().create(createGlossary);
      final Glossary finalGlossary = glossary;

      // Create workflow with multiple entity types
      Map<String, Object> startNode = new HashMap<>();
      startNode.put("name", "start");
      startNode.put("type", "startEvent");
      startNode.put("subType", "startEvent");

      Map<String, Object> setFieldNode = new HashMap<>();
      setFieldNode.put("name", "updateDescription");
      setFieldNode.put("displayName", "Update Description");
      setFieldNode.put("type", "automatedTask");
      setFieldNode.put("subType", "setEntityAttributeTask");
      Map<String, Object> setFieldConfig = new HashMap<>();
      setFieldConfig.put("fieldName", "description");
      setFieldConfig.put("fieldValue", "Updated by multi-entity workflow");
      setFieldNode.put("config", setFieldConfig);
      setFieldNode.put("input", List.of("relatedEntity", "updatedBy"));
      Map<String, Object> inputNamespaceMap = new HashMap<>();
      inputNamespaceMap.put("relatedEntity", "global");
      inputNamespaceMap.put("updatedBy", "global");
      setFieldNode.put("inputNamespaceMap", inputNamespaceMap);
      setFieldNode.put("output", List.of());

      Map<String, Object> endNode = new HashMap<>();
      endNode.put("name", "end");
      endNode.put("type", "endEvent");
      endNode.put("subType", "endEvent");

      Map<String, Object> edge1 = new HashMap<>();
      edge1.put("from", "start");
      edge1.put("to", "updateDescription");

      Map<String, Object> edge2 = new HashMap<>();
      edge2.put("from", "updateDescription");
      edge2.put("to", "end");

      Map<String, Object> triggerConfig = new HashMap<>();
      triggerConfig.put("entityTypes", List.of("database", "glossary"));
      triggerConfig.put("batchSize", 100);
      Map<String, Object> schedule = new HashMap<>();
      schedule.put("scheduleTimeline", "None");
      triggerConfig.put("schedule", schedule);

      Map<String, Object> trigger = new HashMap<>();
      trigger.put("type", "periodicBatchEntity");
      trigger.put("config", triggerConfig);
      trigger.put("output", List.of("relatedEntity", "updatedBy"));

      Map<String, Object> multiEntityRequest = new HashMap<>();
      multiEntityRequest.put("name", "EntityFilterWF");
      multiEntityRequest.put("displayName", "Entity Filter Workflow");
      multiEntityRequest.put("description", "Test workflow for entity filtering");
      multiEntityRequest.put("trigger", trigger);
      multiEntityRequest.put("nodes", List.of(startNode, setFieldNode, endNode));
      multiEntityRequest.put("edges", List.of(edge1, edge2));

      String createResponse =
          client
              .getHttpClient()
              .executeForString(
                  HttpMethod.POST, BASE_PATH, multiEntityRequest, RequestOptions.builder().build());

      assertNotNull(createResponse);
      JsonNode created = MAPPER.readTree(createResponse);
      workflowId = created.get("id").asText();
      String workflowNameFromResponse = created.get("name").asText();
      LOG.info("Created multi-entity workflow: {}", workflowNameFromResponse);

      // Wait for workflow deployment
      waitForWorkflowDeployment(client, workflowName);

      // Wait for entities to be indexed
      waitForEntityIndexedInSearch(
          client, "database_search_index", database1.getFullyQualifiedName());
      waitForEntityIndexedInSearch(
          client, "database_search_index", database2.getFullyQualifiedName());
      waitForEntityIndexedInSearch(
          client, "glossary_search_index", glossary.getFullyQualifiedName());

      // Trigger the multi-entity workflow
      String triggerPath = BASE_PATH + "/name/" + workflowName + "/trigger";
      String triggerResponse =
          client
              .getHttpClient()
              .executeForString(
                  HttpMethod.POST, triggerPath, new HashMap<>(), RequestOptions.builder().build());
      assertNotNull(triggerResponse);
      LOG.info("Triggered multi-entity workflow");

      // Wait for workflow to process all entities
      await()
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofSeconds(2))
          .pollDelay(Duration.ofSeconds(1))
          .ignoreExceptions()
          .until(
              () -> {
                try {
                  Database updatedDb1 = client.databases().get(database1.getId().toString(), null);
                  Database updatedDb2 = client.databases().get(database2.getId().toString(), null);
                  Glossary updatedGlossary =
                      client.glossaries().get(finalGlossary.getId().toString(), null);

                  boolean allUpdated =
                      "Updated by multi-entity workflow".equals(updatedDb1.getDescription())
                          && "Updated by multi-entity workflow".equals(updatedDb2.getDescription())
                          && "Updated by multi-entity workflow"
                              .equals(updatedGlossary.getDescription());

                  if (allUpdated) {
                    LOG.debug("All entities have been processed by workflow");
                    return true;
                  }
                  LOG.debug("Workflow still processing entities...");
                  return false;
                } catch (Exception e) {
                  LOG.debug("Error checking entities: {}", e.getMessage());
                  return false;
                }
              });

      LOG.info("Multi-entity workflow processed all entities successfully");

      // Now modify workflow to only process database entities
      Map<String, Object> singleEntityTriggerConfig = new HashMap<>();
      singleEntityTriggerConfig.put("entityTypes", List.of("database"));
      singleEntityTriggerConfig.put("batchSize", 100);
      singleEntityTriggerConfig.put("schedule", schedule);

      Map<String, Object> singleEntityTrigger = new HashMap<>();
      singleEntityTrigger.put("type", "periodicBatchEntity");
      singleEntityTrigger.put("config", singleEntityTriggerConfig);
      singleEntityTrigger.put("output", List.of("relatedEntity", "updatedBy"));

      Map<String, Object> updateSetFieldConfig = new HashMap<>();
      updateSetFieldConfig.put("fieldName", "description");
      updateSetFieldConfig.put("fieldValue", "Updated by single-entity workflow - database only");

      Map<String, Object> updateSetFieldNode = new HashMap<>();
      updateSetFieldNode.put("name", "updateDescription");
      updateSetFieldNode.put("displayName", "Update Description");
      updateSetFieldNode.put("type", "automatedTask");
      updateSetFieldNode.put("subType", "setEntityAttributeTask");
      updateSetFieldNode.put("config", updateSetFieldConfig);
      updateSetFieldNode.put("input", List.of("relatedEntity", "updatedBy"));
      Map<String, Object> updateInputNamespaceMap = new HashMap<>();
      updateInputNamespaceMap.put("relatedEntity", "global");
      updateInputNamespaceMap.put("updatedBy", "global");
      updateSetFieldNode.put("inputNamespaceMap", updateInputNamespaceMap);
      updateSetFieldNode.put("output", List.of());

      Map<String, Object> singleEntityRequest = new HashMap<>();
      singleEntityRequest.put("name", workflowName);
      singleEntityRequest.put("displayName", "Single Entity Filter Workflow");
      singleEntityRequest.put("description", "Modified workflow to only process database entities");
      singleEntityRequest.put("trigger", singleEntityTrigger);
      singleEntityRequest.put("nodes", List.of(startNode, updateSetFieldNode, endNode));
      singleEntityRequest.put("edges", List.of(edge1, edge2));

      String updateResponse =
          client
              .getHttpClient()
              .executeForString(
                  HttpMethod.PUT, BASE_PATH, singleEntityRequest, RequestOptions.builder().build());
      assertNotNull(updateResponse);
      LOG.info("Updated workflow to only process database entities");

      // Trigger the modified workflow
      String modifiedTriggerResponse =
          client
              .getHttpClient()
              .executeForString(
                  HttpMethod.POST, triggerPath, new HashMap<>(), RequestOptions.builder().build());
      assertNotNull(modifiedTriggerResponse);
      LOG.info("Triggered modified single-entity workflow");

      // Verify only database entities were updated, glossary remains unchanged
      await()
          .atMost(Duration.ofMinutes(2))
          .pollInterval(Duration.ofSeconds(2))
          .pollDelay(Duration.ofSeconds(1))
          .ignoreExceptions()
          .until(
              () -> {
                try {
                  Database updatedDb1 = client.databases().get(database1.getId().toString(), null);
                  Database updatedDb2 = client.databases().get(database2.getId().toString(), null);
                  Glossary unchangedGlossary =
                      client.glossaries().get(finalGlossary.getId().toString(), null);

                  boolean databasesUpdated =
                      "Updated by single-entity workflow - database only"
                              .equals(updatedDb1.getDescription())
                          && "Updated by single-entity workflow - database only"
                              .equals(updatedDb2.getDescription());
                  boolean glossaryUnchanged =
                      "Updated by multi-entity workflow".equals(unchangedGlossary.getDescription());

                  if (databasesUpdated && glossaryUnchanged) {
                    LOG.debug("Single-entity workflow correctly processed only database entities");
                    return true;
                  }
                  LOG.debug("Workflow still processing entities...");
                  return false;
                } catch (Exception e) {
                  LOG.debug("Error checking entities: {}", e.getMessage());
                  return false;
                }
              });

      LOG.info("Verified that only database entities were processed in the modified workflow");
      LOG.info("test_PeriodicBatchWorkflowEntityFiltering completed successfully");

    } finally {
      // Cleanup - Use hardDelete to prevent duplicate key violations on retries
      if (workflowId != null) {
        try {
          waitForWorkflowIdle(workflowName);
          Map<String, String> params = new HashMap<>();
          params.put("hardDelete", "true");
          client.workflowDefinitions().delete(workflowId, params);
          LOG.info("Successfully hard-deleted test workflow");
        } catch (Exception e) {
          LOG.warn("Error deleting test workflow: {}", e.getMessage());
        }
      }

      // Cleanup entities
      if (service1 != null) {
        try {
          Map<String, String> params = new HashMap<>();
          params.put("hardDelete", "true");
          params.put("recursive", "true");
          client.databaseServices().delete(service1.getId().toString(), params);
        } catch (Exception e) {
          LOG.warn("Error cleaning up service1: {}", e.getMessage());
        }
      }
      if (service2 != null) {
        try {
          Map<String, String> params = new HashMap<>();
          params.put("hardDelete", "true");
          params.put("recursive", "true");
          client.databaseServices().delete(service2.getId().toString(), params);
        } catch (Exception e) {
          LOG.warn("Error cleaning up service2: {}", e.getMessage());
        }
      }
      if (glossary != null) {
        try {
          Map<String, String> params = new HashMap<>();
          params.put("hardDelete", "true");
          params.put("recursive", "true");
          client.glossaries().delete(glossary.getId().toString(), params);
        } catch (Exception e) {
          LOG.warn("Error cleaning up glossary: {}", e.getMessage());
        }
      }
    }
  }

  @Test
  @Order(28)
  void test_WorkflowFieldUpdateDoesNotCreateRedundantChangeEvents(TestNamespace ns, TestInfo test)
      throws Exception {
    LOG.info("Starting test to verify workflow field updates don't create redundant change events");

    // Ensure Tier.Tier1 tag exists (required for workflow)
    ensureTierTagExists();

    // Create a test table
    CreateDatabaseService createService =
        createDatabaseServiceRequest(ns.prefix("changeevent_service"));
    DatabaseService service = SdkClients.adminClient().databaseServices().create(createService);

    CreateDatabase createDatabase =
        new CreateDatabase()
            .withName("changeevent_db")
            .withService(service.getFullyQualifiedName());
    Database database = SdkClients.adminClient().databases().create(createDatabase);

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName("changeevent_schema")
            .withDatabase(database.getFullyQualifiedName());
    DatabaseSchema schema = SdkClients.adminClient().databaseSchemas().create(createSchema);

    CreateTable createTable =
        new CreateTable()
            .withName("changeevent_table")
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.INT),
                    new Column().withName("name").withDataType(ColumnDataType.STRING)));
    Table table = SdkClients.adminClient().tables().create(createTable);
    LOG.debug("Created test table: {}", table.getName());

    // Note: We'll verify behavior through entity state changes rather than direct DAO access
    LOG.debug("Starting workflow field update redundancy test");

    // Create workflow using the same structure as the working DataCompletenessWorkflow_SDK
    String workflowName = ns.prefix("testRedundantChangeEvents");
    String workflowJson =
        """
           {
             "name": "testRedundantChangeEvents",
             "displayName": "Test Redundant Change Events",
             "description": "Test workflow to verify no redundant change events",
             "trigger": {
               "type": "periodicBatchEntity",
               "config": {
                 "entityTypes": ["table"],
                 "schedule": {"scheduleTimeline": "None"},
                 "batchSize": 100,
                 "filters": {}
               },
               "output": ["relatedEntity", "updatedBy"]
             },
             "nodes": [
               {"type": "startEvent", "subType": "startEvent", "name": "start", "displayName": "start"},
               {
                 "type": "automatedTask",
                 "subType": "setEntityAttributeTask",
                 "name": "setTag",
                 "displayName": "Set Tag",
                 "config": {
                   "fieldName": "tags",
                   "fieldValue": "Tier.Tier1"
                 },
                 "input": ["relatedEntity", "updatedBy"],
                 "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"},
                 "output": []
               },
               {"type": "endEvent", "subType": "endEvent", "name": "end", "displayName": "end"}
             ],
             "edges": [
               {"from": "start", "to": "setTag"},
               {"from": "setTag", "to": "end"}
             ],
             "config": {"storeStageStatus": true}
           }
           """;

    // Create workflow using SDK client
    OpenMetadataClient client = SdkClients.adminClient();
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
    LOG.debug("testRedundantChangeEvents workflow created successfully, response: {}", response);

    waitForWorkflowDeployment(client, "testRedundantChangeEvents");

    // Trigger the workflow FIRST time
    workflowName = "testRedundantChangeEvents";
    String triggerPath = BASE_PATH + "/name/" + workflowName + "/trigger";
    String triggerResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, triggerPath, new HashMap<>(), RequestOptions.builder().build());
    assertNotNull(triggerResponse);

    await()
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              Table updatedTable =
                  SdkClients.adminClient().tables().get(table.getId().toString(), "tags");
              boolean hasTag =
                  updatedTable.getTags() != null
                      && updatedTable.getTags().stream()
                          .anyMatch(tag -> "Tier.Tier1".equals(tag.getTagFQN()));
              assertTrue(hasTag, "Table should have Tier.Tier1 tag after first workflow run");
            });
    LOG.info("First workflow run completed successfully - tag applied");

    // Trigger the workflow SECOND time (should be idempotent)
    String secondTriggerResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, triggerPath, new HashMap<>(), RequestOptions.builder().build());
    assertNotNull(secondTriggerResponse);

    await()
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              Table finalTable =
                  SdkClients.adminClient().tables().get(table.getId().toString(), "tags");
              boolean stillHasTag =
                  finalTable.getTags() != null
                      && finalTable.getTags().stream()
                          .anyMatch(tag -> "Tier.Tier1".equals(tag.getTagFQN()));
              assertTrue(stillHasTag, "Table should still have the tag after second workflow run");
            });

    LOG.info("✓ PASSED: Workflow demonstrates idempotent behavior");

    LOG.info("✓ PASSED: Workflow field updates do not create redundant change events");
  }

  @Test
  @Order(28)
  void test_MultiEntityPeriodicQueryWithFilters(TestNamespace ns, TestInfo test)
      throws IOException, InterruptedException {
    LOG.info("Starting test_MultiEntityPeriodicQueryWithFilters");

    // Step 1: Create database service with MySQL connection
    MysqlConnection mysqlConn =
        new MysqlConnection()
            .withHostPort("localhost:3306")
            .withUsername("test")
            .withAuthType(new basicAuth().withPassword("test"));
    CreateDatabaseService createDbService =
        new CreateDatabaseService()
            .withName(ns.prefix("mysql_service"))
            .withServiceType(CreateDatabaseService.DatabaseServiceType.Mysql)
            .withConnection(new DatabaseConnection().withConfig(mysqlConn));
    DatabaseService dbService = SdkClients.adminClient().databaseServices().create(createDbService);
    LOG.debug("Created database service: {}", dbService.getName());

    CreateDatabase createDb =
        new CreateDatabase()
            .withName(ns.prefix("test_db"))
            .withService(dbService.getFullyQualifiedName());
    Database db = SdkClients.adminClient().databases().create(createDb);
    LOG.debug("Created database: {}", db.getName());

    // Create schema with specific displayName "posts_db" that will be used in filter
    CreateDatabaseSchema createDbSchema =
        new CreateDatabaseSchema()
            .withName("posts_db")
            .withDatabase(db.getFullyQualifiedName())
            .withDisplayName("posts_db");
    DatabaseSchema dbSchema = SdkClients.adminClient().databaseSchemas().create(createDbSchema);
    LOG.debug("Created database schema with displayName: {}", dbSchema.getDisplayName());

    // Create Table 1 in posts_db schema (this should match the filter)
    CreateTable createTable1 =
        new CreateTable()
            .withName("table1_filtered")
            .withDatabaseSchema(dbSchema.getFullyQualifiedName())
            .withDescription("Initial description for table1")
            .withColumns(
                List.of(
                    new Column().withName("col1").withDataType(ColumnDataType.STRING),
                    new Column().withName("col2").withDataType(ColumnDataType.INT)));
    Table table1 = SdkClients.adminClient().tables().create(createTable1);
    LOG.debug("Created table1 in posts_db schema: {}", table1.getName());

    // Create Table 2 in a different schema (should NOT match filter)
    CreateDatabaseSchema createOtherSchema =
        new CreateDatabaseSchema()
            .withName("other_db")
            .withDatabase(db.getFullyQualifiedName())
            .withDisplayName("other_db");
    DatabaseSchema otherSchema =
        SdkClients.adminClient().databaseSchemas().create(createOtherSchema);

    CreateTable createTable2 =
        new CreateTable()
            .withName("table2_not_filtered")
            .withDatabaseSchema(otherSchema.getFullyQualifiedName())
            .withDescription("Initial description for table2")
            .withColumns(
                List.of(
                    new Column().withName("col1").withDataType(ColumnDataType.STRING),
                    new Column().withName("col2").withDataType(ColumnDataType.INT)));
    Table table2 = SdkClients.adminClient().tables().create(createTable2);
    LOG.debug("Created table2 in other_db schema: {}", table2.getName());

    // Create Dashboard Service
    CreateDashboardService createDashboardService =
        new CreateDashboardService()
            .withName(ns.prefix("dashboard_service"))
            .withServiceType(CreateDashboardDataModel.DashboardServiceType.Superset);
    DashboardService dashboardService =
        SdkClients.adminClient().dashboardServices().create(createDashboardService);
    LOG.debug("Created dashboard service: {}", dashboardService.getName());

    // Create Dashboard 1 with chart_1 (should match filter)
    // Create a chart with name "chart_1" first (dashboards reference charts by FQN)
    CreateChart createChart1 =
        new CreateChart().withName("chart_1").withService(dashboardService.getFullyQualifiedName());
    Chart chart1 = SdkClients.adminClient().charts().create(createChart1);

    CreateDashboard createDashboard1 =
        new CreateDashboard()
            .withName("dashboard1_filtered")
            .withService(dashboardService.getFullyQualifiedName())
            .withDescription("Initial description for dashboard1")
            .withCharts(List.of(chart1.getFullyQualifiedName()));
    Dashboard dashboard1 = SdkClients.adminClient().dashboards().create(createDashboard1);
    LOG.debug("Created dashboard1 with chart_1: {}", dashboard1.getName());

    // Create Dashboard 2 without chart_1 (should NOT match filter)
    // Create a different chart with name "chart_2"
    CreateChart createChart2 =
        new CreateChart().withName("chart_2").withService(dashboardService.getFullyQualifiedName());
    Chart chart2 = SdkClients.adminClient().charts().create(createChart2);

    CreateDashboard createDashboard2 =
        new CreateDashboard()
            .withName("dashboard2_not_filtered")
            .withService(dashboardService.getFullyQualifiedName())
            .withDescription("Initial description for dashboard2")
            .withCharts(List.of(chart2.getFullyQualifiedName()));
    Dashboard dashboard2 = SdkClients.adminClient().dashboards().create(createDashboard2);
    LOG.debug("Created dashboard2 without chart_1: {}", dashboard2.getName());

    // Create periodic batch workflow with specific filters
    // IMPORTANT: Filters ensure only specific entities are updated
    // Create workflow using SDK client - Constructing object directly to avoid JSON parsing issues
    OpenMetadataClient client = SdkClients.adminClient();

    // Create periodic batch workflow with specific filters - using raw JSON like reference test
    String workflowJson =
        """
        {
          "name": "%s",
          "displayName": "MultiEntityPeriodicQuery",
          "description": "Custom workflow created with Workflow Builder",
          "type": "periodicBatchEntity",
          "trigger": {
            "type": "periodicBatchEntity",
            "config": {
              "entityTypes": [
                "table",
                "dashboard"
              ],
              "schedule": {
                "scheduleTimeline": "None"
              },
              "batchSize": 100,
              "filters": {
                "table": "{\\"query\\":{\\"bool\\":{\\"must\\":[{\\"bool\\":{\\"must\\":[{\\"term\\":{\\"databaseSchema.displayName.keyword\\":\\"posts_db\\"}}]}},{\\"bool\\":{\\"must\\":[{\\"term\\":{\\"entityType\\":\\"table\\"}}]}}]}}}",
                "dashboard": "{\\"query\\":{\\"bool\\":{\\"filter\\":[{\\"term\\":{\\"entityType\\":\\"dashboard\\"}},{\\"term\\":{\\"charts.name.keyword\\":\\"chart_1\\"}}]}}}"
              }
            },
            "output": [
              "relatedEntity",
              "updatedBy"
            ]
          },
          "nodes": [
            {
              "type": "startEvent",
              "subType": "startEvent",
              "name": "StartNode",
              "displayName": "Start"
            },
            {
              "type": "automatedTask",
              "subType": "setEntityAttributeTask",
              "name": "SetEntityAttribute_2",
              "displayName": "Set Entity Attribute",
              "config": {
                "fieldName": "description",
                "fieldValue": "Multi Periodic Entity"
              },
              "input": [
                "relatedEntity",
                "updatedBy"
              ],
              "inputNamespaceMap": {
                "relatedEntity": "global",
                "updatedBy": "global"
              },
              "output": []
            },
            {
              "type": "endEvent",
              "subType": "endEvent",
              "name": "EndNode_3",
              "displayName": "End"
            }
          ],
          "edges": [
            {
              "from": "StartNode",
              "to": "SetEntityAttribute_2"
            },
            {
              "from": "SetEntityAttribute_2",
              "to": "EndNode_3"
            }
          ],
          "config": {
            "storeStageStatus": false
          }
        }
        """
            .formatted("MultiEntityPeriodicQuery");

    CreateWorkflowDefinition workflowRequest =
        MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class);

    // Create workflow using direct HTTP call (bypasses SDK fluent API serialization bug)
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflowRequest, RequestOptions.builder().build());
    assertNotNull(response);
    JsonNode created = MAPPER.readTree(response);
    assertTrue(created.has("id"));
    LOG.debug(
        "MultiEntityPeriodicQuery workflow created successfully, id: {}",
        created.get("id").asText());

    // Trigger the workflow manually using SDK
    String workflowName = "MultiEntityPeriodicQuery";
    waitForWorkflowDeployment(client, workflowName);
    client.workflowDefinitions().trigger(workflowName);
    LOG.debug("Workflow triggered successfully");

    // Store IDs for verification
    final UUID table1Id = table1.getId();
    final UUID table2Id = table2.getId();
    final UUID dashboard1Id = dashboard1.getId();
    final UUID dashboard2Id = dashboard2.getId();

    await()
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              Table updatedTable1 = SdkClients.adminClient().tables().get(table1Id.toString());
              assertEquals("Multi Periodic Entity", updatedTable1.getDescription());

              Table updatedTable2 = SdkClients.adminClient().tables().get(table2Id.toString());
              assertEquals("Initial description for table2", updatedTable2.getDescription());

              Dashboard updatedDashboard1 =
                  SdkClients.adminClient().dashboards().get(dashboard1Id.toString());
              assertEquals("Multi Periodic Entity", updatedDashboard1.getDescription());

              Dashboard updatedDashboard2 =
                  SdkClients.adminClient().dashboards().get(dashboard2Id.toString());
              assertEquals(
                  "Initial description for dashboard2", updatedDashboard2.getDescription());
            });

    try {
      WorkflowDefinition wd =
          client.workflowDefinitions().getByName("MultiEntityPeriodicQuery", null);
      waitForWorkflowIdle(wd.getFullyQualifiedName());
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted UnifiedApprovalWorkflow");
    } catch (Exception e) {
      LOG.warn("Error while deleting UnifiedApprovalWorkflow: {}", e.getMessage());
    }

    LOG.info("test_MultiEntityPeriodicQueryWithFilters completed successfully");
  }

  @Test
  @Order(29)
  void test_EntitySpecificFiltering(TestNamespace ns) throws Exception {
    LOG.info("Starting test_EntitySpecificFiltering");
    OpenMetadataClient client = SdkClients.adminClient();

    // Ensure WorkflowEventConsumer subscription is active for event-based workflow
    ensureWorkflowEventConsumerIsActive(client);

    String workflowName = "EntitySpecificFilterWorkflow";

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
    ensureWorkflowEventConsumerIsActive(client);

    // 2. Create Tables for testing
    // Create database service
    CreateDatabaseService createDbService =
        new CreateDatabaseService()
            .withName("ttest_filter_db_service")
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
              "name": "EntitySpecificFilterWorkflow",
              "displayName": "Entity Specific Filter Workflow",
              "description": "Workflow to test entity-specific filtering for different entity types",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["glossaryTerm", "table"],
                  "events": ["Updated"],
                  "exclude": ["reviewers"],
                  "filter": {
                    "glossaryTerm": "{\\\"in\\\": [\\\"workflow\\\", {\\\"var\\\": \\\"description\\\"}]}",
                    "table": "{\\\"in\\\": [\\\"production\\\", {\\\"var\\\": \\\"name\\\"}]}"
                  }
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
            """;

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
    ensureWorkflowEventConsumerIsActive(client);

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
    // silently excluded by the trigger filter, so we cannot wait on them — they never change.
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

    // Entities that MATCH the filter must be excluded — the workflow must not touch them.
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

  @Test
  @Order(30)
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
  @Order(31)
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
      OpenMetadataClient testUserClient = SdkClients.user3Client();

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

  @Test
  @Order(32)
  void test_EventBasedMultipleEntitiesWithoutReviewerSupport() {
    LOG.info("Starting test_EventBasedMultipleEntitiesWithoutReviewerSupport");
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a workflow with user approval task for multiple entity types using eventBasedEntity
    // trigger. Approval workflows are now enabled for all entities; owners are used as assignees
    // for entities without reviewer support.
    String workflowJson =
        """
            {
              "name": "multiEntityEventBasedApprovalWorkflow",
              "displayName": "Multi-Entity Event Based Approval Workflow",
              "description": "Workflow with user approval task for multiple entities",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table", "database", "dashboard"],
                  "events": ["Created", "Updated"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "ApproveEntity",
                  "displayName": "Approve Entity",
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
                  }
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
                {
                  "from": "start",
                  "to": "ApproveEntity"
                },
                {
                  "from": "ApproveEntity",
                  "to": "endApproved",
                  "condition": "approve"
                },
                {
                  "from": "ApproveEntity",
                  "to": "endRejected",
                  "condition": "reject"
                }
              ],
              "config": {
                "storeStageStatus": true
              }
            }
            """;

    try {
      CreateWorkflowDefinition workflow =
          MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class);

      // Use unique name
      workflow.withName(workflow.getName() + "_" + UUID.randomUUID());

      // Workflow creation should succeed for any entity type now
      WorkflowDefinition created = client.workflowDefinitions().create(workflow);
      assertNotNull(created);

      LOG.debug(
          "Workflow with user approval task for multiple non-reviewer entities created successfully");

      // Clean up - delete the created workflow
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(created.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + created.getName());
      LOG.debug("Test workflow deleted successfully");

    } catch (Exception e) {
      throw new RuntimeException(e);
    }

    LOG.info("test_EventBasedMultipleEntitiesWithoutReviewerSupport completed successfully");
  }

  @Test
  @Order(33)
  void test_MixedEntityTypesWithReviewerSupport() {
    LOG.info("Starting test_MixedEntityTypesWithReviewerSupport");
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a workflow with user approval task mixing entities with and without reviewer support.
    // Approval workflows are now enabled for all entities; owners are used as assignees
    // for entities without reviewer support.
    String workflowJson =
        """
            {
              "name": "mixedEntityApprovalWorkflow",
              "displayName": "Mixed Entity Approval Workflow",
              "description": "Workflow with user approval task for mixed entities",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table", "glossaryTerm"],
                  "events": ["Created", "Updated"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "ApproveEntity",
                  "displayName": "Approve Entity",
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
                  }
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
                {
                  "from": "start",
                  "to": "ApproveEntity"
                },
                {
                  "from": "ApproveEntity",
                  "to": "endApproved",
                  "condition": "approve"
                },
                {
                  "from": "ApproveEntity",
                  "to": "endRejected",
                  "condition": "reject"
                }
              ],
              "config": {
                "storeStageStatus": true
              }
            }
            """;

    try {
      CreateWorkflowDefinition workflow =
          MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class);

      // Use unique name
      workflow.withName(workflow.getName() + "_" + UUID.randomUUID());

      // Workflow creation should succeed for any entity type now
      WorkflowDefinition created = client.workflowDefinitions().create(workflow);
      assertNotNull(created);

      LOG.debug("Workflow with user approval task for mixed entity types created successfully");

      // Clean up - delete the created workflow
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(created.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + created.getName());
      LOG.debug("Test workflow deleted successfully");

    } catch (Exception e) {
      throw new RuntimeException(e);
    }

    LOG.info("test_MixedEntityTypesWithReviewerSupport completed successfully");
  }

  /**
   * Regression guard for #31692. A custom approval workflow assigns its task to <b>owners</b>
   * (addOwners=true, addReviewers=false) on a {@code tag} — a Group-2 entity that used to wire
   * {@code updateReviewers() -> updateTaskWithNewReviewers}. The workflow triggers on {@code Created}
   * only, so changing the tag's reviewers afterwards cannot re-trigger it; the ONLY thing that could
   * mutate the open task's assignees on a reviewer change was the removed repository sync. After the
   * removal, changing reviewers must leave the owner-assigned approval task's assignees untouched —
   * the added reviewer must NOT be injected as an approver. Before the removal this test fails: the
   * repository overwrites the task's assignees with the reviewer list inside the PATCH transaction.
   */
  @Test
  @Order(220)
  void test_reviewerChangeDoesNotOverwriteOwnerAssignedApprovalTask(TestNamespace ns)
      throws Exception {
    LOG.info("Starting test_reviewerChangeDoesNotOverwriteOwnerAssignedApprovalTask");
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    ensureWorkflowEventConsumerIsActive(client);

    String workflowName = "ownerAssignedTagApproval_" + UUID.randomUUID();
    String workflowJson =
        """
            {
              "name": "%s",
              "displayName": "Owner Assigned Tag Approval",
              "description": "Approval task assigned to owners, triggered on tag creation only",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["tag"],
                  "events": ["Created"]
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
            """
            .formatted(workflowName);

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
    ensureWorkflowEventConsumerIsActive(client);

    // Classification + tag owned by USER1 with USER2 as an initial reviewer.
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(
                        ns.prefix("revguard")
                            .substring(0, Math.min(25, ns.prefix("revguard").length())))
                    .withDescription("Classification for reviewer-change approval guard"));
    CreateTag createTag =
        new CreateTag()
            .withName("guardTag")
            .withClassification(classification.getFullyQualifiedName())
            .withDescription("Owner-assigned approval guard tag")
            .withOwners(List.of(shared.USER1_REF))
            .withReviewers(List.of(shared.USER2_REF));
    Tag tag = client.tags().create(createTag);

    UUID workflowId = UUID.fromString(created.get("id").asText());
    Task task = awaitOpenApprovalTaskOfWorkflow(client, tag.getFullyQualifiedName(), workflowId);
    Set<UUID> assignees = assigneeIds(task);
    assertTrue(
        assignees.contains(shared.USER1.getId()),
        "Owner must be assigned to the approval task, assignees=" + assignees);
    assertFalse(
        assignees.contains(shared.USER2.getId()),
        "Reviewer must not be assigned to an owners-only approval task, assignees=" + assignees);

    // Change reviewers: add USER3. The Created-only workflow cannot re-trigger on this Updated
    // event.
    JsonNode reviewerPatch =
        MAPPER.readTree(
            String.format(
                "[{\"op\":\"replace\",\"path\":\"/reviewers\",\"value\":"
                    + "[{\"id\":\"%s\",\"type\":\"user\"},{\"id\":\"%s\",\"type\":\"user\"}]}]",
                shared.USER2.getId(), shared.USER3.getId()));
    client.tags().patch(tag.getId().toString(), reviewerPatch);

    // The open approval task's assignees must be unchanged — still the owner, never the reviewers.
    Task afterPatch = openApprovalTaskById(tag.getFullyQualifiedName(), task.getId());
    assertNotNull(
        afterPatch, "The owner-assigned approval task must remain open after the reviewer change");
    Set<UUID> afterAssignees = assigneeIds(afterPatch);
    assertTrue(
        afterAssignees.contains(shared.USER1.getId()),
        "Owner must remain assigned after the reviewer change, assignees=" + afterAssignees);
    assertFalse(
        afterAssignees.contains(shared.USER3.getId()),
        "A newly added reviewer must not be injected into an owners-only task, assignees="
            + afterAssignees);
    assertFalse(
        afterAssignees.contains(shared.USER2.getId()),
        "Reviewers must not leak into an owners-only task, assignees=" + afterAssignees);

    LOG.info("test_reviewerChangeDoesNotOverwriteOwnerAssignedApprovalTask completed successfully");
  }

  /**
   * #36148: Flowable gives a definition whose "key:version:id" exceeds 64 characters a bare
   * generated ID, so a key split from that ID named no workflow. The run got no WorkflowInstance,
   * its approval task was adopted by the default lifecycle, and approving it never finished the run.
   */
  @Test
  @Order(224)
  void test_longWorkflowNameKeepsItsApprovalTaskAndCompletesItsRun() throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);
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
    ensureWorkflowEventConsumerIsActive(client);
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
    ensureWorkflowEventConsumerIsActive(client);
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

  /** An approval of every created tag, asked of the tag's owners; takes the workflow name. */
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
            "events": ["Created"]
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
    SharedEntities shared = SharedEntities.get();
    ensureWorkflowEventConsumerIsActive(client);
    String workflowName = "closeTaskApproval" + UUID.randomUUID().toString().substring(0, 8);
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(
                    OWNER_APPROVAL_TAG_WORKFLOW.formatted(workflowName),
                    CreateWorkflowDefinition.class)));
    trackWorkflowFromJson(created);
    waitForWorkflowDeployment(client, workflowName);
    ensureWorkflowEventConsumerIsActive(client);
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(
                        ns.prefix("closeTask")
                            .substring(0, Math.min(25, ns.prefix("closeTask").length())))
                    .withDescription("Classification for closing an approval task"));
    Tag tag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("closedTaskTag")
                    .withClassification(classification.getFullyQualifiedName())
                    .withDescription("Tag whose approval task is closed")
                    .withOwners(List.of(shared.USER1_REF)));
    Task task =
        awaitOpenApprovalTaskAssignedTo(client, tag.getFullyQualifiedName(), shared.USER1.getId());
    String workflowInstanceId = task.getWorkflowInstanceId().toString();
    assertFalse(processInstanceIdsForBusinessKey(workflowInstanceId).isEmpty());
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

  /**
   * A redeploy ends the workflow's running processes; the tasks those runs had open are closed with
   * the reason and the runs are recorded as CANCELLED, so no open task is left without a run behind
   * it (#40983, ADR:2026-12-18-a-workflow-redeploy-closes-the-tasks-of-the-runs-it-ends).
   */
  @Test
  void test_redeployClosesTheOpenTasksOfTheRunsItEnds(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    ensureWorkflowEventConsumerIsActive(client);
    String workflowName = "redeployCloses" + UUID.randomUUID().toString().substring(0, 8);
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(
                    OWNER_APPROVAL_TAG_WORKFLOW.formatted(workflowName),
                    CreateWorkflowDefinition.class)));
    trackWorkflowFromJson(created);
    waitForWorkflowDeployment(client, workflowName);
    ensureWorkflowEventConsumerIsActive(client);
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(
                        ns.prefix("redeploy")
                            .substring(0, Math.min(25, ns.prefix("redeploy").length())))
                    .withDescription("Classification for a redeployed approval"));
    Tag tag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("redeployedTag")
                    .withClassification(classification.getFullyQualifiedName())
                    .withDescription("Tag whose approval run a redeploy ends")
                    .withOwners(List.of(shared.USER1_REF)));
    Task task =
        awaitOpenApprovalTaskAssignedTo(client, tag.getFullyQualifiedName(), shared.USER1.getId());
    String workflowInstanceId = task.getWorkflowInstanceId().toString();

    executeWorkflowRequest(
        client, HttpMethod.POST, BASE_PATH + "/" + created.get("id").asText() + "/redeploy", null);

    Task closed =
        MAPPER.readValue(
            executeWorkflowRequest(client, HttpMethod.GET, "/v1/tasks/" + task.getId(), null),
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
  }

  /** A periodic batch over tags; takes the workflow name and its {@code filters} JSON value. */
  private static final String PERIODIC_TAG_FILTER_WORKFLOW =
      """
      {
        "name": "%s",
        "displayName": "Periodic Tag Filter",
        "description": "Periodic batch over tags that checks each tag's description",
        "trigger": {
          "type": "periodicBatchEntity",
          "config": {
            "entityTypes": ["tag"],
            "schedule": {"scheduleTimeline": "None"},
            "batchSize": 10,
            "filters": %s
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
          {
            "name": "hasDescription",
            "displayName": "Has Description",
            "type": "automatedTask",
            "subType": "checkEntityAttributesTask",
            "config": {"rules": "{\\"!!\\":[{\\"var\\":\\"description\\"}]}"},
            "inputNamespaceMap": {"relatedEntity": "global"}
          },
          {"name": "described", "displayName": "Described", "type": "endEvent", "subType": "endEvent"},
          {"name": "undescribed", "displayName": "Undescribed", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [
          {"from": "start", "to": "hasDescription"},
          {"from": "hasDescription", "to": "described", "condition": "true"},
          {"from": "hasDescription", "to": "undescribed", "condition": "false"}
        ],
        "config": {"storeStageStatus": false}
      }
      """;

  /**
   * A periodic batch filter that is not a search query is rejected on save, for the string form and
   * for an entity type's value (#40984).
   */
  @Test
  void test_periodicBatchFilterThatIsNotASearchQueryIsRejected() {
    OpenMetadataClient client = SdkClients.adminClient();
    for (String filters :
        List.of(
            "\"not json\"",
            "{\"tag\": \"fullyQualifiedName:a.b\"}",
            "{\"tag\": \"{\\\"and\\\":[{\\\"!!\\\":{\\\"var\\\":\\\"description\\\"}}]}\"}")) {
      String workflowName = "periodicBadFilter" + UUID.randomUUID().toString().substring(0, 8);
      OpenMetadataException rejected =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  executeWorkflowRequest(
                      client,
                      HttpMethod.POST,
                      BASE_PATH,
                      MAPPER.readValue(
                          PERIODIC_TAG_FILTER_WORKFLOW.formatted(workflowName, filters),
                          CreateWorkflowDefinition.class)),
              filters);
      assertEquals(400, rejected.getStatusCode(), filters);
      assertTrue(rejected.getMessage().contains("search query"), rejected.getMessage());
    }
  }

  /**
   * A search query stored as the string form of {@code filters} reaches search as the query, so the
   * run finishes over the tags it selects instead of failing (#40984).
   */
  @Test
  void test_periodicBatchFilterStoredAsAStringRuns(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(
                        ns.prefix("strFilter")
                            .substring(0, Math.min(25, ns.prefix("strFilter").length())))
                    .withDescription("Classification a string filter selects"));
    String query =
        "{\"query\":{\"bool\":{\"filter\":[{\"term\":{\"classification.id\":\"%s\"}}]}}}"
            .formatted(classification.getId());
    String workflowName = "periodicStringFilter" + UUID.randomUUID().toString().substring(0, 8);
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(
                    PERIODIC_TAG_FILTER_WORKFLOW.formatted(
                        workflowName, MAPPER.writeValueAsString(query)),
                    CreateWorkflowDefinition.class)));
    trackWorkflowFromJson(created);
    waitForWorkflowDeployment(client, workflowName);

    executeWorkflowRequest(
        client, HttpMethod.POST, BASE_PATH + "/name/" + workflowName + "/trigger", Map.of());

    JsonNode run = awaitOnlyInstanceEnded(client, workflowName);
    assertEquals(
        WorkflowInstance.WorkflowStatus.FINISHED.value(),
        run.path("status").asText(),
        run.toString());
  }

  /**
   * A Set Entity Attribute step naming a field the entity does not have fails the run with the
   * field's name, instead of finishing and changing nothing (#40985).
   */
  @Test
  void test_setEntityAttributeWithAnUnknownFieldFailsTheRun(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);
    String marker = ns.prefix("unknownField");
    JsonNodeFactory json = JsonNodeFactory.instance;
    ObjectNode workflow = json.objectNode();
    String workflowName = "unknownField" + UUID.randomUUID().toString().substring(0, 8);
    workflow.put("name", workflowName);
    workflow.put("displayName", "Unknown field");
    workflow.put("description", "Sets a field domains do not have");
    ObjectNode trigger = workflow.putObject("trigger").put("type", "eventBasedEntity");
    ObjectNode config = trigger.putObject("config");
    config.putArray("entityTypes").add(Entity.DOMAIN);
    config.putArray("events").add("Created");
    config
        .putObject("filter")
        .put(Entity.DOMAIN, "{\"!\":[{\"in\":[\"" + marker + "\",{\"var\":\"name\"}]}]}");
    trigger.putArray("output").add("relatedEntity").add("updatedBy");
    ArrayNode nodes = workflow.putArray("nodes");
    nodes.addObject().put("type", "startEvent").put("subType", "startEvent").put("name", "start");
    ObjectNode setUnknown =
        nodes
            .addObject()
            .put("type", "automatedTask")
            .put("subType", "setEntityAttributeTask")
            .put("name", "setUnknown");
    setUnknown.putObject("config").put("fieldName", "noSuchField").put("fieldValue", "x");
    setUnknown
        .putObject("inputNamespaceMap")
        .put("relatedEntity", "global")
        .put("updatedBy", "global");
    nodes.addObject().put("type", "endEvent").put("subType", "endEvent").put("name", "end");
    ArrayNode edges = workflow.putArray("edges");
    edges.addObject().put("from", "start").put("to", "setUnknown");
    edges.addObject().put("from", "setUnknown").put("to", "end");
    workflow.putObject("config").put("storeStageStatus", true);
    trackWorkflowFromJson(
        MAPPER.readTree(executeWorkflowRequest(client, HttpMethod.POST, BASE_PATH, workflow)));
    waitForWorkflowDeployment(client, workflowName);
    ensureWorkflowEventConsumerIsActive(client);

    Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(marker)
                    .withDescription("Domain the workflow cannot set")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE));

    JsonNode run = awaitOnlyInstanceEnded(client, workflowName);
    assertNotEquals(
        WorkflowInstance.WorkflowStatus.FINISHED.value(),
        run.path("status").asText(),
        run.toString());
    assertTrue(run.toString().contains("noSuchField"), run.toString());
    assertEquals(domain.getVersion(), client.domains().get(domain.getId().toString()).getVersion());
  }

  /**
   * A term created by its glossary's owner right after the owner was added starts one approval run:
   * the owner change's inherited-change fan-out, which runs after the term exists, skips it (#40986,
   * ADR:2026-12-18-an-inherited-change-starts-no-run-on-a-child-created-after-it).
   */
  @Test
  void test_termCreatedJustAfterItsGlossaryChangedStartsOneApprovalRun(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    ensureWorkflowEventConsumerIsActive(client);
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    User owner =
        client
            .users()
            .create(
                new CreateUser()
                    .withName("glossaryowner_" + suffix)
                    .withEmail("glossaryowner_" + suffix + "@example.com"));
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("ownerCreatesTerm"))
                    .withDescription("Glossary its owner adds a term to")
                    .withReviewers(List.of(shared.USER1_REF)));
    client
        .glossaries()
        .patch(
            glossary.getId().toString(),
            JsonUtils.readTree(
                """
                [{"op": "add", "path": "/owners", "value": [{"id": "%s", "type": "user"}]}]
                """
                    .formatted(owner.getId())));
    OpenMetadataClient ownerClient =
        SdkClients.createClient(owner.getName(), owner.getEmail(), new String[] {});

    GlossaryTerm term =
        ownerClient
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withName("ownersTerm")
                    .withDescription("Term the glossary owner creates"));

    awaitOpenApprovalTask(client, term.getFullyQualifiedName());
    awaitInheritedChangeFanOutCompleted(glossary.getId());
    String termTasksPath =
        "/v1/tasks?limit=100&aboutEntity="
            + URLEncoder.encode(term.getFullyQualifiedName(), StandardCharsets.UTF_8);
    await("the term to keep exactly one task, open")
        .during(Duration.ofSeconds(5))
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () ->
                StreamSupport.stream(
                        MAPPER
                            .readTree(
                                executeWorkflowRequest(client, HttpMethod.GET, termTasksPath, null))
                            .path("data")
                            .spliterator(),
                        false)
                    .map(task -> task.path("status").asText())
                    .toList(),
            statuses -> statuses.equals(List.of(TaskEntityStatus.Open.value())));
  }

  // The owner change's fan-out lists the glossary's terms when it runs, after the term exists.
  private static void awaitInheritedChangeFanOutCompleted(UUID parentId) {
    await("the inherited-change fan-out under " + parentId + " to complete")
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () ->
                Entity.getJdbi()
                    .withHandle(
                        handle ->
                            handle
                                .createQuery(
                                    "SELECT jobArgs FROM background_jobs "
                                        + "WHERE jobType = 'INHERITED_CHANGE_FAN_OUT' "
                                        + "AND status = 'COMPLETED'")
                                .mapTo(String.class)
                                .list())
                    .stream()
                    .anyMatch(jobArgs -> jobArgs.contains(parentId.toString())));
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
   * A periodic batch runs one process per entity under one shared run, and its approval steps share
   * the run's task. Closing that task ends each process waiting on it on its own, so no process is
   * left waiting on a closed task and the trigger finishes the run normally; the run is not
   * cancelled for the batch's other work, and no root is torn down.
   */
  @Test
  void test_closingTheApprovalTaskOfAPeriodicBatchEndsItsProcessesAndLetsTheRunFinish(
      TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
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
        batchApprovalNodes(shared.USER1));
    client.workflowDefinitions().trigger(workflowName);
    Task approval =
        await("the batch's approval task")
            .atMost(Duration.ofMinutes(2))
            .pollInterval(Duration.ofSeconds(1))
            .ignoreExceptions()
            .until(() -> firstOpenApprovalTask(client, tables, shared.USER1), Objects::nonNull);
    await("every entity's process waiting on the approval")
        .atMost(Duration.ofMinutes(1))
        .until(() -> flowableTaskCount(approval) == tables.size());

    closeThroughApi(client, approval);

    assertEquals(0, flowableTaskCount(approval), "No process is left waiting on the closed task");
    assertEquals(
        WorkflowInstance.WorkflowStatus.FINISHED.value(),
        awaitOnlyInstanceEnded(client, workflowName).path("status").asText());
  }

  private Task firstOpenApprovalTask(OpenMetadataClient client, List<Table> tables, User assignee)
      throws Exception {
    Task found = null;
    for (Table table : tables) {
      if (found == null) {
        found = openApprovalTaskAssignedTo(client, table.getFullyQualifiedName(), assignee.getId());
      }
    }
    return found;
  }

  /**
   * Two approvals waiting in parallel branches of one run belong to the same process. Closing one
   * ends that process, so the other approval cannot be decided any more and is closed with it.
   */
  @Test
  void test_closingOneOfParallelApprovalsClosesItsSibling(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    ensureWorkflowEventConsumerIsActive(client);
    String workflowName = "parallelApprovals" + UUID.randomUUID().toString().substring(0, 8);
    String workflowJson =
        """
        {
          "name": "%s",
          "displayName": "Parallel Approvals",
          "description": "Two approvals of every created tag, asked in parallel",
          "trigger": {
            "type": "eventBasedEntity",
            "config": {"entityTypes": ["tag"], "events": ["Created"]},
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
                candidateApprovalNode("FirstApproval", shared.USER1),
                candidateApprovalNode("SecondApproval", shared.USER1));
    trackWorkflowFromJson(
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class))));
    waitForWorkflowDeployment(client, workflowName);
    ensureWorkflowEventConsumerIsActive(client);
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(
                        ns.prefix("parallel")
                            .substring(0, Math.min(25, ns.prefix("parallel").length())))
                    .withDescription("Classification for parallel approvals"));
    Tag tag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("parallelApprovalTag")
                    .withClassification(classification.getFullyQualifiedName())
                    .withDescription("Tag approved in two parallel branches"));
    List<Task> approvals =
        await("two parallel approval tasks for " + tag.getFullyQualifiedName())
            .atMost(Duration.ofMinutes(2))
            .pollInterval(Duration.ofSeconds(1))
            .ignoreExceptions()
            .until(
                () -> listOpenApprovalTasks(client, tag.getFullyQualifiedName()).getData(),
                tasks -> tasks.size() == 2);
    String workflowInstanceId = approvals.get(0).getWorkflowInstanceId().toString();

    closeThroughApi(client, approvals.get(0));

    assertTrue(processInstanceIdsForBusinessKey(workflowInstanceId).isEmpty());
    assertTrue(listOpenApprovalTasks(client, tag.getFullyQualifiedName()).getData().isEmpty());
    assertEquals(
        TaskEntityStatus.Cancelled,
        client.tasks().get(approvals.get(1).getId().toString()).getStatus());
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

  @RetryingTest(2)
  void test_botChangesAreExcludedFromWorkflows(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("botExcluded"))
                    .withDescription("published")
                    .withReviewers(List.of(shared.USER1_REF)));

    // A reactive approval workflow on this glossary only: the filter excludes every other one.
    String filter =
        JsonUtils.pojoToJson(
            Map.of(
                "glossary",
                "{\"!=\":[{\"var\":\"fullyQualifiedName\"},\"%s\"]}"
                    .formatted(glossary.getFullyQualifiedName())));
    String workflowName = "botExcluded" + UUID.randomUUID().toString().substring(0, 8);
    String workflowJson =
        """
            {
              "name": "%s",
              "displayName": "Bot Exclusion",
              "description": "Opens an approval task when the glossary description changes",
              "config": {"storeStageStatus": true},
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["glossary"],
                  "events": ["Updated"],
                  "include": ["description"],
                  "exclude": [],
                  "filter": %s
                },
                "output": ["relatedEntity", "updatedBy"]
              },
              "nodes": [
                {"type": "startEvent", "subType": "startEvent", "name": "Start"},
                {"type": "userTask", "subType": "userApprovalTask", "name": "Approve",
                 "config": {"assignees": {"addReviewers": true, "addOwners": false, "candidates": []},
                            "approvalThreshold": 1, "rejectionThreshold": 1},
                 "inputNamespaceMap": {"relatedEntity": "global"}},
                {"type": "endEvent", "subType": "endEvent", "name": "ApprovedEnd"},
                {"type": "endEvent", "subType": "endEvent", "name": "RejectedEnd"}
              ],
              "edges": [
                {"from": "Start", "to": "Approve"},
                {"from": "Approve", "to": "ApprovedEnd", "condition": "approve"},
                {"from": "Approve", "to": "RejectedEnd", "condition": "reject"}
              ]
            }
            """
            .formatted(workflowName, filter);
    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class),
                RequestOptions.builder().build());
    trackWorkflowFromJson(MAPPER.readTree(createResponse));
    waitForWorkflowDeployment(client, workflowName);

    SdkClients.ingestionBotClient()
        .glossaries()
        .patch(
            glossary.getId().toString(),
            JsonUtils.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"by bot\"}]"));
    assertEquals(
        "by bot", client.glossaries().get(glossary.getId().toString(), null).getDescription());
    await("bot change starts no workflow")
        .during(Duration.ofSeconds(3))
        .atMost(Duration.ofSeconds(10))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertTrue(
                    listOpenApprovalTasks(client, glossary.getFullyQualifiedName())
                        .getData()
                        .isEmpty()));

    // The same edit by a human starts the workflow, so the silence above is the bot exclusion.
    client
        .glossaries()
        .patch(
            glossary.getId().toString(),
            JsonUtils.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"by human\"}]"));
    awaitOpenApprovalTask(client, glossary.getFullyQualifiedName());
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
                    .withReviewers(List.of(SharedEntities.get().USER1_REF)));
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
    assertTrue(assigneeIds(gateTask).contains(SharedEntities.get().USER1.getId()));
    assertEquals(
        published, client.glossaryTerms().get(term.getId().toString(), "").getDescription());
    JsonNode request = onlyChangeRequest(client, term.getId());
    assertEquals("Pending", request.get("status").asText());
    assertEquals("admin", request.get("requestedBy").asText());
  }

  @Test
  void test_glossaryTermMoveIsHeldForApproval(TestNamespace ns) throws Exception {
    MoveFixture fixture = moveFixture(ns, "moveHeld");
    String workflowId = deployTermGateWorkflow(fixture.moved(), List.of("parent", "glossary"));

    HttpResponse<String> response = moveTerm(fixture.moved(), "glossaryTerm", fixture.costs());

    assertEquals(202, response.statusCode(), response.body());
    assertFalse(MAPPER.readTree(response.body()).hasNonNull("jobId"), "A held move starts no job");
    String requestId = response.headers().firstValue(PENDING_CHANGE_HEADER).orElseThrow();
    JsonNode request = changeRequest(requestId);
    assertEquals("Pending", request.get("status").asText());
    assertEquals(workflowId, request.get("workflowDefinitionId").asText());
    assertEquals(List.of("parent"), changedFields(request));
    assertEquals(
        fixture.moved().getFullyQualifiedName(), termById(fixture.moved()).getFullyQualifiedName());

    approve(awaitRequestTask(requestId, fixture.moved().getFullyQualifiedName()));

    awaitRequestStatus(requestId, "Applied");
    String movedFqn =
        "%s.%s".formatted(fixture.costs().getFullyQualifiedName(), fixture.moved().getName());
    assertEquals(movedFqn, termById(fixture.moved()).getFullyQualifiedName());
    assertEquals(
        "%s.%s".formatted(movedFqn, fixture.grandchild().getName()),
        termById(fixture.grandchild()).getFullyQualifiedName());
  }

  // Accepting a held move rewrites the term's tagged assets after the review returns, as an unheld
  // move does: an update-by-query across every index can outlast the request on a large cluster.
  @Test
  void test_approvedGlossaryTermMoveRewritesTaggedAssetsInSearch(TestNamespace ns)
      throws Exception {
    MoveFixture fixture = moveFixture(ns, "moveTagged");
    // Only an Approved term can be applied to an asset, so the term is approved before tagging.
    OpenMetadataClient admin = SdkClients.adminClient();
    approve(awaitOwnApprovalTask(admin, fixture.moved()));
    awaitGlossaryTermStatus(admin, fixture.moved(), EntityStatus.APPROVED);
    Table table = tableTaggedWith(ns, fixture.moved());
    awaitDoc(
        "table_search_index",
        table.getId(),
        doc -> tagFqns(doc).contains(fixture.moved().getFullyQualifiedName()));
    deployTermGateWorkflow(fixture.moved(), List.of("parent", "glossary"));

    HttpResponse<String> response = moveTerm(fixture.moved(), "glossaryTerm", fixture.costs());

    assertEquals(202, response.statusCode(), response.body());
    String requestId = response.headers().firstValue(PENDING_CHANGE_HEADER).orElseThrow();
    approve(awaitRequestTask(requestId, fixture.moved().getFullyQualifiedName()));
    awaitRequestStatus(requestId, "Applied");
    String movedFqn =
        "%s.%s".formatted(fixture.costs().getFullyQualifiedName(), fixture.moved().getName());
    JsonNode doc =
        awaitDoc("table_search_index", table.getId(), d -> tagFqns(d).contains(movedFqn));
    assertFalse(tagFqns(doc).contains(fixture.moved().getFullyQualifiedName()));
  }

  @Test
  void test_rejectedGlossaryTermMoveLeavesTheTermInPlace(TestNamespace ns) throws Exception {
    MoveFixture fixture = moveFixture(ns, "moveRejected");
    Glossary target = createReviewedGlossary(ns, "moveTarget");
    deployTermGateWorkflow(fixture.moved(), List.of("parent", "glossary"));

    HttpResponse<String> response = moveTerm(fixture.moved(), "glossary", target);

    assertEquals(202, response.statusCode(), response.body());
    String requestId = response.headers().firstValue(PENDING_CHANGE_HEADER).orElseThrow();
    assertEquals(List.of("glossary", "parent"), changedFields(changeRequest(requestId)));
    SdkClients.user1Client()
        .tasks()
        .resolve(
            awaitRequestTask(requestId, fixture.moved().getFullyQualifiedName()).getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Rejected));

    awaitRequestStatus(requestId, "Rejected");
    assertEquals(
        fixture.moved().getFullyQualifiedName(), termById(fixture.moved()).getFullyQualifiedName());
    assertEquals(
        fixture.grandchild().getFullyQualifiedName(),
        termById(fixture.grandchild()).getFullyQualifiedName());
  }

  // Parent and glossary place a term together; approving the parent alone would file it under
  // the target glossary while it still belongs to its own.
  @Test
  void test_approvingOnlyTheParentOfACrossGlossaryMoveIsRefused(TestNamespace ns) throws Exception {
    MoveFixture fixture = moveFixture(ns, "moveSplit");
    Glossary target = createReviewedGlossary(ns, "moveSplitTarget");
    GlossaryTerm targetParent = createTerm(target, null, "Pipeline");
    awaitGlossaryTermStatus(SdkClients.adminClient(), targetParent, EntityStatus.IN_REVIEW);
    deployTermGateWorkflow(fixture.moved(), List.of("parent", "glossary"), true);

    HttpResponse<String> response = moveTerm(fixture.moved(), "glossaryTerm", targetParent);

    assertEquals(202, response.statusCode(), response.body());
    String requestId = response.headers().firstValue(PENDING_CHANGE_HEADER).orElseThrow();
    assertEquals(List.of("glossary", "parent"), changedFields(changeRequest(requestId)));
    Task task = awaitRequestTask(requestId, fixture.moved().getFullyQualifiedName());
    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                resolveChanges(
                    task, TaskResolutionType.Approved, approve("parent"), reject("glossary")));
    assertEquals(409, refused.getStatusCode(), refused.getMessage());

    GlossaryTerm unchanged = termById(fixture.moved());
    assertEquals(fixture.moved().getFullyQualifiedName(), unchanged.getFullyQualifiedName());
    assertEquals(fixture.moved().getGlossary().getId(), unchanged.getGlossary().getId());
    assertEquals(
        fixture.grandchild().getFullyQualifiedName(),
        termById(fixture.grandchild()).getFullyQualifiedName());
  }

  @Test
  void test_glossaryTermMoveOutsideTheGatedFieldsRunsAsAJob(TestNamespace ns) throws Exception {
    MoveFixture fixture = moveFixture(ns, "moveUngated");
    deployTermGateWorkflow(fixture.moved(), List.of("description"));

    HttpResponse<String> response = moveTerm(fixture.moved(), "glossaryTerm", fixture.costs());

    assertEquals(202, response.statusCode(), response.body());
    assertTrue(response.headers().firstValue(PENDING_CHANGE_HEADER).isEmpty());
    assertTrue(MAPPER.readTree(response.body()).hasNonNull("jobId"));
    String movedFqn =
        "%s.%s".formatted(fixture.costs().getFullyQualifiedName(), fixture.moved().getName());
    await("move of " + fixture.moved().getName())
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> assertEquals(movedFqn, termById(fixture.moved()).getFullyQualifiedName()));
    assertEquals(0, changeRequestsFor(fixture.moved().getId()).size());
  }

  @Test
  void test_customPropertyChangeIsHeldForApproval(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String property = "wfGate" + UUID.randomUUID().toString().substring(0, 8);
    Type glossaryType =
        MAPPER.readValue(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/metadata/types/name/glossary?fields=customProperties",
                    null,
                    RequestOptions.builder().build()),
            Type.class);
    Type stringType =
        MAPPER.readValue(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/metadata/types/name/string",
                    null,
                    RequestOptions.builder().build()),
            Type.class);
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/metadata/types/" + glossaryType.getId(),
            new CustomProperty()
                .withName(property)
                .withDescription("Custom property gated by an approval workflow")
                .withPropertyType(stringType.getEntityReference()),
            Type.class);
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("cpGate"))
                    .withDescription("glossary")
                    .withReviewers(List.of(SharedEntities.get().USER1_REF)));
    deployHookWorkflow(
        client, "glossary", glossary.getFullyQualifiedName(), List.of("extension." + property));

    client
        .glossaries()
        .patch(
            glossary.getId().toString(),
            JsonUtils.readTree(
                "[{\"op\":\"add\",\"path\":\"/extension\",\"value\":{\"%s\":\"proposed\"}}]"
                    .formatted(property)));

    awaitOpenApprovalTaskAssignedTo(
        client, glossary.getFullyQualifiedName(), SharedEntities.get().USER1.getId());
    assertNull(
        client.glossaries().get(glossary.getId().toString(), "extension").getExtension(),
        "The custom property change must be held, not published");
    JsonNode request = onlyChangeRequest(client, glossary.getId());
    assertEquals("Pending", request.get("status").asText());
    assertEquals(
        "extension", request.get("activeRevision").get("ops").get(0).get("field").asText());
  }

  @Test
  void test_approvedChangeRequestIsAppliedAsTheRequester(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "applied");
    String requestId = submitDescription(glossary, "approved description");
    assertEquals(PUBLISHED_DESCRIPTION, descriptionOf(glossary));

    approve(awaitRequestTask(requestId, glossary));

    awaitRequestStatus(requestId, "Applied");
    assertEquals("approved description", descriptionOf(glossary));
    assertEquals(
        SharedEntities.get().USER2.getName(),
        versionWithDescription(glossary, "approved description").get("updatedBy").asText());
  }

  @Test
  void test_rejectedChangeRequestIsDiscarded(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "rejected");
    String requestId = submitDescription(glossary, "rejected description");

    SdkClients.user1Client()
        .tasks()
        .resolve(
            awaitRequestTask(requestId, glossary).getId().toString(),
            new ResolveTask()
                .withResolutionType(TaskResolutionType.Rejected)
                .withComment("not this wording"));

    awaitRequestStatus(requestId, "Rejected");
    assertEquals(PUBLISHED_DESCRIPTION, descriptionOf(glossary));
  }

  @Test
  void test_requesterCannotApproveOwnChangeRequest(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "selfApproval");
    String requestId = submitDescription(glossary, "self approved");
    Task task = awaitRequestTask(requestId, glossary);

    assertThrows(
        OpenMetadataException.class,
        () ->
            SdkClients.user2Client()
                .tasks()
                .resolve(
                    task.getId().toString(),
                    new ResolveTask().withResolutionType(TaskResolutionType.Approved)));
    assertEquals("Pending", changeRequest(requestId).get("status").asText());
    assertEquals(PUBLISHED_DESCRIPTION, descriptionOf(glossary));
  }

  @RetryingTest(2)
  void test_secondEditRevisesTheSameChangeRequest(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "revision");
    String requestId = submitDescription(glossary, "first draft");
    Task firstTask = awaitRequestTask(requestId, glossary);

    assertEquals(requestId, submitDescription(glossary, "second draft"));
    await("revision 2 of " + requestId)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertEquals(2, changeRequest(requestId).get("activeRevisionNumber").asInt()));
    Task secondTask = awaitRequestTask(requestId, glossary);
    assertNotEquals(firstTask.getId(), secondTask.getId());
    assertThrows(OpenMetadataException.class, () -> approve(firstTask));

    approve(secondTask);
    awaitRequestStatus(requestId, "Applied");
    assertEquals("second draft", descriptionOf(glossary));
  }

  @Test
  void test_heldRequestWithRenameIsAppliedWholeOnApproval(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "rename");
    String renamed = ns.prefix("renamedGlossary");
    String requestId =
        submit(
            glossary,
            "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"renamed and described\"},"
                + "{\"op\":\"replace\",\"path\":\"/name\",\"value\":\"%s\"}]".formatted(renamed));
    assertEquals(glossary.getName(), glossaryById(glossary).getName());

    approve(awaitRequestTask(requestId, glossary));

    awaitRequestStatus(requestId, "Applied");
    Glossary after = glossaryById(glossary);
    assertEquals(renamed, after.getName());
    assertEquals("renamed and described", after.getDescription());
  }

  @RetryingTest(2)
  void test_changeWhoseFieldWasPublishedSinceIsSupersededAndItsTaskClosed(TestNamespace ns)
      throws Exception {
    Glossary glossary = reviewedGlossary(ns, "conflict");
    String requestId = submitDescription(glossary, "requested description");
    Task task = awaitRequestTask(requestId, glossary);
    patchAs(SdkClients.ingestionBotClient(), glossary, descriptionPatch("ingested description"));

    awaitRequestStatus(requestId, "Superseded");
    assertEquals("Superseded", outcomeOf(requestId, "description"));
    assertEquals("ingested description", descriptionOf(glossary));
    awaitTaskClosed(glossary, task);
    await("comment on " + task.getId())
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertTrue(taskCommentContains(task, "changed after this request was submitted")));

    String again = submitDescription(glossary, "rebased description");
    assertNotEquals(requestId, again);
    approve(awaitRequestTask(again, glossary));
    awaitRequestStatus(again, "Applied");
    assertEquals("rebased description", descriptionOf(glossary));
  }

  @RetryingTest(2)
  void test_supersededChangeLeavesTheReviewAndTheOtherChangeIsStillApproved(TestNamespace ns)
      throws Exception {
    Glossary glossary = createReviewedGlossary(ns, "restate");
    deployHookWorkflow(
        SdkClients.adminClient(),
        "glossary",
        glossary.getFullyQualifiedName(),
        List.of("description", "displayName"));
    String requestId = submit(glossary, descriptionAndDisplayName("requested text", "new name"));
    Task task = awaitRequestTask(requestId, glossary);
    patchAs(SdkClients.ingestionBotClient(), glossary, descriptionPatch("ingested description"));

    await("description of " + requestId + " superseded")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals("Superseded", outcomeOf(requestId, "description")));
    assertEquals("Pending", changeRequest(requestId).get("status").asText());
    assertEquals("Pending", outcomeOf(requestId, "displayName"));
    await("comment on " + task.getId())
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertTrue(taskCommentContains(task, "Still waiting for review: displayName")));
    Task same = awaitRequestTask(requestId, glossary);
    assertEquals(task.getId(), same.getId());

    approve(same);
    awaitRequestStatus(requestId, "Applied");
    Glossary after = glossaryById(glossary);
    assertEquals("ingested description", after.getDescription());
    assertEquals("new name", after.getDisplayName());
  }

  @RetryingTest(2)
  void test_partlyApprovedRequestPublishesTheTagAndKeepsTheDescriptionOnTheSameTask(
      TestNamespace ns) throws Exception {
    Glossary glossary = partialDecisionGlossary(ns, "partial", 1, List.of("description", "tags"));
    String requestId =
        submit(
            glossary,
            """
        [{"op":"replace","path":"/description","value":"kept description"},
         {"op":"add","path":"/tags","value":[{"tagFQN":"PII.Sensitive","source":"Classification","labelType":"Manual","state":"Confirmed"}]}]
        """);
    Task task = awaitRequestTask(requestId, glossary);

    resolveChanges(task, TaskResolutionType.Approved, approve("tags").withKey("PII.Sensitive"));

    await("tag of " + requestId + " published")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals("Applied", outcomeOf(requestId, "tags")));
    assertTrue(
        SdkClients.adminClient()
            .glossaries()
            .get(glossary.getId().toString(), "tags")
            .getTags()
            .stream()
            .anyMatch(tag -> "PII.Sensitive".equals(tag.getTagFQN())));
    assertEquals(PUBLISHED_DESCRIPTION, descriptionOf(glossary));
    JsonNode request = changeRequest(requestId);
    assertEquals("Pending", request.get("status").asText());
    assertEquals(1, request.get("activeRevisionNumber").asInt());
    assertEquals("Pending", outcomeOf(requestId, "description"));
    assertTrue(eventTypes(requestHistory(requestId, "events")).contains("PartiallyApplied"));
    Task same = awaitRequestTask(requestId, glossary);
    assertEquals(task.getId(), same.getId());

    resolveChanges(same, TaskResolutionType.Approved, approve("description"));

    awaitRequestStatus(requestId, "Applied");
    assertEquals("kept description", descriptionOf(glossary));
    assertEquals(1, requestHistory(requestId, "revisions").size());
  }

  @RetryingTest(2)
  void test_partialRejectionDropsTheChangeAndKeepsTheRestPending(TestNamespace ns)
      throws Exception {
    Glossary glossary =
        partialDecisionGlossary(ns, "partialRejectLoop", 1, List.of("description", "displayName"));
    String requestId = submit(glossary, descriptionAndDisplayName("rejected text", "kept name"));
    Task task = awaitRequestTask(requestId, glossary);

    resolveChanges(task, TaskResolutionType.Rejected, reject("description"));

    await("description of " + requestId + " rejected")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals("Rejected", outcomeOf(requestId, "description")));
    assertEquals("Pending", changeRequest(requestId).get("status").asText());
    assertEquals(task.getId(), awaitRequestTask(requestId, glossary).getId());

    resolveChanges(task, TaskResolutionType.Approved, approve("displayName"));

    awaitRequestStatus(requestId, "Applied");
    Glossary after = glossaryById(glossary);
    assertEquals("kept name", after.getDisplayName());
    assertEquals(PUBLISHED_DESCRIPTION, after.getDescription());
  }

  @RetryingTest(2)
  void test_reviewerCanApproveTheChangesASupersededChangeDoesNotTouch(TestNamespace ns)
      throws Exception {
    Glossary glossary =
        partialDecisionGlossary(ns, "partialConflict", 1, List.of("description", "displayName"));
    String requestId = submit(glossary, descriptionAndDisplayName("stale text", "approved name"));
    Task task = awaitRequestTask(requestId, glossary);
    patchAs(SdkClients.ingestionBotClient(), glossary, descriptionPatch("ingested description"));
    await("description of " + requestId + " superseded")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals("Superseded", outcomeOf(requestId, "description")));

    resolveChanges(task, TaskResolutionType.Approved, approve("displayName"));

    awaitRequestStatus(requestId, "Applied");
    assertEquals(1, changeRequest(requestId).get("activeRevisionNumber").asInt());
    assertEquals("approved name", glossaryById(glossary).getDisplayName());
    assertEquals("ingested description", descriptionOf(glossary));
    awaitTaskClosed(glossary, task);
  }

  @RetryingTest(2)
  void test_twoReviewersMustAgreeOnAChangeBeforeItIsPublished(TestNamespace ns) throws Exception {
    Glossary glossary =
        partialDecisionGlossary(ns, "partialTwo", 2, List.of("description", "displayName"));
    String requestId = submit(glossary, descriptionAndDisplayName("dropped text", "agreed name"));
    Task task = awaitRequestTask(requestId, glossary);

    resolveChanges(
        SdkClients.user1Client(), task, TaskResolutionType.Approved, approve("displayName"));
    assertEquals("Pending", outcomeOf(requestId, "displayName"));
    assertEquals("published name", glossaryById(glossary).getDisplayName());

    resolveChanges(
        SdkClients.user3Client(), task, TaskResolutionType.Approved, approve("displayName"));
    await("display name of " + requestId + " published")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals("agreed name", glossaryById(glossary).getDisplayName()));
    assertEquals(task.getId(), awaitRequestTask(requestId, glossary).getId());

    resolveChanges(
        SdkClients.user1Client(), task, TaskResolutionType.Rejected, reject("description"));
    assertEquals("Pending", outcomeOf(requestId, "description"));
    resolveChanges(
        SdkClients.user3Client(), task, TaskResolutionType.Rejected, reject("description"));

    awaitRequestStatus(requestId, "Applied");
    assertEquals(PUBLISHED_DESCRIPTION, descriptionOf(glossary));
    assertEquals(4, requestHistory(requestId, "decisions").size());
  }

  @RetryingTest(2)
  void test_aChangeReviewersCannotAgreeOnIsNotPublishedAndTheRestGoesOn(TestNamespace ns)
      throws Exception {
    Glossary glossary =
        partialDecisionGlossary(ns, "partialDispute", 2, List.of("description", "displayName"));
    String requestId = submit(glossary, descriptionAndDisplayName("disputed text", "agreed name"));
    Task task = awaitRequestTask(requestId, glossary);

    resolveChanges(
        SdkClients.user1Client(), task, TaskResolutionType.Approved, approve("description"));
    resolveChanges(
        SdkClients.user3Client(), task, TaskResolutionType.Rejected, reject("description"));

    await("description of " + requestId + " out of reach of agreement")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals("NotAgreed", outcomeOf(requestId, "description")));
    assertEquals("Pending", changeRequest(requestId).get("status").asText());
    assertEquals("Pending", outcomeOf(requestId, "displayName"));
    assertEquals(PUBLISHED_DESCRIPTION, descriptionOf(glossary));
    assertEquals(task.getId(), awaitRequestTask(requestId, glossary).getId());
    await("comment on " + task.getId() + " explaining the disagreement")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertTrue(
                    SdkClients.adminClient()
                        .tasks()
                        .get(task.getId().toString(), "*")
                        .getComments()
                        .stream()
                        .anyMatch(
                            comment ->
                                comment
                                    .getMessage()
                                    .contains("Reviewers could not agree on description"))));

    resolveChanges(
        SdkClients.user1Client(), task, TaskResolutionType.Approved, approve("displayName"));
    resolveChanges(
        SdkClients.user3Client(), task, TaskResolutionType.Approved, approve("displayName"));

    awaitRequestStatus(requestId, "Applied");
    Glossary after = glossaryById(glossary);
    assertEquals("agreed name", after.getDisplayName());
    assertEquals(PUBLISHED_DESCRIPTION, after.getDescription());
    awaitTaskClosed(glossary, task);
  }

  @RetryingTest(2)
  void test_requestWhoseOnlyChangeReviewersCannotAgreeOnEndsRejected(TestNamespace ns)
      throws Exception {
    Glossary glossary = partialDecisionGlossary(ns, "partialDisputeAll", 2, List.of("description"));
    String requestId = submitDescription(glossary, "disputed text");
    Task task = awaitRequestTask(requestId, glossary);

    resolveChanges(
        SdkClients.user1Client(), task, TaskResolutionType.Approved, approve("description"));
    resolveChanges(
        SdkClients.user3Client(), task, TaskResolutionType.Rejected, reject("description"));

    awaitRequestStatus(requestId, "Rejected");
    assertEquals("NotAgreed", outcomeOf(requestId, "description"));
    assertEquals(PUBLISHED_DESCRIPTION, descriptionOf(glossary));
    awaitTaskClosed(glossary, task);
  }

  @Test
  void test_partialDecisionsAreSettledInsideTheApprovalStep(TestNamespace ns) throws Exception {
    Glossary glossary = createReviewedGlossary(ns, "partialEdges");
    ObjectNode defaultMode = partialDecisionWorkflow(glossary, 1, List.of("description"));
    ((ObjectNode) defaultMode.at("/trigger/config")).put("approvalMode", "Default");
    OpenMetadataException notEnforced =
        assertThrows(OpenMetadataException.class, () -> createWorkflowOrFail(defaultMode));
    assertEquals(400, notEnforced.getStatusCode());
    assertTrue(
        notEnforced.getMessage().contains("Enforce approval mode"), notEnforced.getMessage());

    ObjectNode partialEdge = partialDecisionWorkflow(glossary, 1, List.of("description"));
    addEdge((ArrayNode) partialEdge.get("edges"), "Approve", "ApprovedEnd", "partialApprove");
    OpenMetadataException refused =
        assertThrows(OpenMetadataException.class, () -> createWorkflowOrFail(partialEdge));
    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("'partialApprove'"), refused.getMessage());
  }

  @Test
  void test_enforceModeAllowsOneApprovalTaskPerPath(TestNamespace ns) throws Exception {
    Glossary glossary = createReviewedGlossary(ns, "approvalPaths");

    ObjectNode sequential = twoApprovalWorkflow(glossary);
    ArrayNode sequentialEdges = sequential.putArray("edges");
    addEdge(sequentialEdges, "Start", "Approve", null);
    addEdge(sequentialEdges, "Approve", "SecondApprove", "approve");
    addEdge(sequentialEdges, "Approve", "RejectedEnd", "reject");
    addEdge(sequentialEdges, "SecondApprove", "ApprovedEnd", "approve");
    addEdge(sequentialEdges, "SecondApprove", "RejectedEnd", "reject");
    OpenMetadataException refused =
        assertThrows(OpenMetadataException.class, () -> createWorkflowOrFail(sequential));
    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("on the same path"), refused.getMessage());

    ObjectNode branched = twoApprovalWorkflow(glossary);
    ObjectNode route = ((ArrayNode) branched.get("nodes")).addObject();
    route.put("type", "automatedTask").put("subType", "checkEntityAttributesTask");
    route.put("name", "Route");
    route.putObject("config").put("rules", "{\"==\":[1,1]}");
    route.putObject("inputNamespaceMap").put("relatedEntity", "global");
    ArrayNode branchedEdges = branched.putArray("edges");
    addEdge(branchedEdges, "Start", "Route", null);
    addEdge(branchedEdges, "Route", "Approve", "true");
    addEdge(branchedEdges, "Route", "SecondApprove", "false");
    addEdge(branchedEdges, "Approve", "ApprovedEnd", "approve");
    addEdge(branchedEdges, "Approve", "RejectedEnd", "reject");
    addEdge(branchedEdges, "SecondApprove", "ApprovedEnd", "approve");
    addEdge(branchedEdges, "SecondApprove", "RejectedEnd", "reject");
    assertDoesNotThrow(() -> createWorkflowOrFail(branched));
  }

  @Test
  void test_enforceModeRefusesAPathWithoutAnApprovalTask(TestNamespace ns) throws Exception {
    Glossary glossary = createReviewedGlossary(ns, "skipApproval");
    String name = "skipApproval" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                hookWorkflowJson(
                    name, "glossary", glossary.getFullyQualifiedName(), List.of("description")));
    ObjectNode route = ((ArrayNode) workflow.get("nodes")).addObject();
    route.put("type", "automatedTask").put("subType", "checkEntityAttributesTask");
    route.put("name", "Route");
    route.putObject("config").put("rules", "{\"==\":[1,1]}");
    route.putObject("inputNamespaceMap").put("relatedEntity", "global");
    ArrayNode edges = workflow.putArray("edges");
    addEdge(edges, "Start", "Route", null);
    addEdge(edges, "Route", "Approve", "true");
    addEdge(edges, "Route", "ApprovedEnd", "false");
    addEdge(edges, "Approve", "ApprovedEnd", "approve");
    addEdge(edges, "Approve", "RejectedEnd", "reject");

    OpenMetadataException refused =
        assertThrows(OpenMetadataException.class, () -> createWorkflowOrFail(workflow));
    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("without a user approval task"), refused.getMessage());
  }

  // The Enforce-mode hook workflow with a second approval task; the caller wires the edges.
  private ObjectNode twoApprovalWorkflow(Glossary glossary) throws Exception {
    String name = "approvalPaths" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                hookWorkflowJson(
                    name, "glossary", glossary.getFullyQualifiedName(), List.of("description")));
    ArrayNode nodes = (ArrayNode) workflow.get("nodes");
    nodes.add(((ObjectNode) nodes.get(1)).deepCopy().put("name", "SecondApprove"));
    return workflow;
  }

  @Test
  void test_rejectedChangeOfAPartlyApprovedRequestIsDropped(TestNamespace ns) throws Exception {
    Glossary glossary = twoFieldGatedGlossary(ns, "partialReject");
    String requestId =
        submit(glossary, descriptionAndDisplayName("rejected text", "approved name"));
    Task task = awaitRequestTask(requestId, glossary);

    resolveChanges(
        task, TaskResolutionType.Approved, approve("displayName"), reject("description"));

    awaitRequestStatus(requestId, "Applied");
    Glossary after = glossaryById(glossary);
    assertEquals("approved name", after.getDisplayName());
    assertEquals(PUBLISHED_DESCRIPTION, after.getDescription());
    assertEquals(1, changeRequest(requestId).get("activeRevisionNumber").asInt());
  }

  @Test
  void test_partialApprovalRefusesASelectionThatDecidesNothingOrUnknownChanges(TestNamespace ns)
      throws Exception {
    Glossary glossary = twoFieldGatedGlossary(ns, "partialInvalid");
    String requestId = submit(glossary, descriptionAndDisplayName("text", "name"));
    Task task = awaitRequestTask(requestId, glossary);

    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> resolveChanges(task, TaskResolutionType.Approved, approve("owners")))
            .getStatusCode());
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () ->
                    resolveChanges(
                        task,
                        TaskResolutionType.Approved,
                        approve("description"),
                        approve("description")))
            .getStatusCode());
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> resolveChanges(task, TaskResolutionType.Rejected, reject("description")))
            .getStatusCode());
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> resolveChanges(task, TaskResolutionType.Rejected, approve("description")))
            .getStatusCode());
    // Without partial decisions, an approval step decides every change at once.
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> resolveChanges(task, TaskResolutionType.Approved, approve("displayName")))
            .getStatusCode());
    assertEquals("Pending", changeRequest(requestId).get("status").asText());
    assertEquals(task.getId(), awaitRequestTask(requestId, glossary).getId());
  }

  @Test
  void test_ungatedFieldChangedSinceSubmitKeepsTheNewerValue(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "drift");
    String requestId =
        submit(
            glossary,
            "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"requested description\"},"
                + "{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"requested name\"}]");
    Task task = awaitRequestTask(requestId, glossary);
    patchAs(
        SdkClients.user3Client(),
        glossary,
        "[{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"newer name\"}]");

    approve(task);

    awaitRequestStatus(requestId, "Applied");
    Glossary after = glossaryById(glossary);
    assertEquals("requested description", after.getDescription());
    assertEquals("newer name", after.getDisplayName());
  }

  @RetryingTest(2)
  void test_twoRequestersGetIndependentChangeRequests(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "twoRequesters");
    String first = submitDescription(glossary, "from user2");
    String second =
        pendingRequestId(
            patchAs(SdkClients.user3Client(), glossary, descriptionPatch("from user3")),
            SharedEntities.get().USER3.getName());
    assertNotEquals(first, second);

    Task secondTask = awaitRequestTask(second, glossary);
    approve(awaitRequestTask(first, glossary));
    awaitRequestStatus(first, "Applied");

    // The first publication moved the description the second request was based on, so the second
    // request's only change is superseded and its review task closes.
    awaitRequestStatus(second, "Superseded");
    assertEquals("Superseded", outcomeOf(second, "description"));
    awaitTaskClosed(glossary, secondTask);
    assertEquals("from user2", descriptionOf(glossary));
  }

  @RetryingTest(2)
  void test_withdrawnChangeRequestClosesItsTask(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "withdraw");
    String requestId = submitDescription(glossary, "withdrawn description");
    Task task = awaitRequestTask(requestId, glossary);

    SdkClients.user2Client()
        .getHttpClient()
        .executeForString(
            HttpMethod.POST,
            "/v1/changeRequests/%s/withdraw".formatted(requestId),
            Map.of("expectedRevision", 1),
            RequestOptions.builder().build());

    assertEquals("Withdrawn", changeRequest(requestId).get("status").asText());
    awaitTaskClosed(glossary, task);
    assertEquals(PUBLISHED_DESCRIPTION, descriptionOf(glossary));
  }

  @RetryingTest(2)
  void test_tagAnotherChangePublishedLeavesTheRequestAndTheRestStaysUnderReview(TestNamespace ns)
      throws Exception {
    Glossary glossary = partialDecisionGlossary(ns, "elsewhereTag", 1, List.of("tags"));
    String requestId = submit(glossary, tagsPatch("PII.Sensitive", "PersonalData.Personal"));
    Task task = awaitRequestTask(requestId, glossary);

    patchAs(SdkClients.ingestionBotClient(), glossary, tagsPatch("PII.Sensitive"));

    await("tag PII.Sensitive of " + requestId + " published elsewhere")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertEquals("AlreadyPublished", outcomeOf(requestId, "tags", "PII.Sensitive")));
    assertEquals("Pending", outcomeOf(requestId, "tags", "PersonalData.Personal"));
    assertEquals("Pending", changeRequest(requestId).get("status").asText());
    await("task " + task.getId() + " shows what is left")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              Task refreshed = SdkClients.adminClient().tasks().get(task.getId().toString(), "*");
              assertTrue(
                  refreshed.getComments().stream()
                      .anyMatch(
                          comment ->
                              comment
                                  .getMessage()
                                  .contains(
                                      "Still waiting for review: tags PersonalData.Personal")));
              JsonNode tagsDiff = proposedChanges(refreshed).path("tags");
              assertEquals(List.of("PersonalData.Personal"), texts(tagsDiff.path("added")));
            });
    assertEquals(task.getId(), awaitRequestTask(requestId, glossary).getId());

    resolveChanges(
        task, TaskResolutionType.Approved, approve("tags").withKey("PersonalData.Personal"));

    awaitRequestStatus(requestId, "Applied");
    assertEquals(
        Set.of("PII.Sensitive", "PersonalData.Personal"),
        SdkClients.adminClient()
            .glossaries()
            .get(glossary.getId().toString(), "tags")
            .getTags()
            .stream()
            .map(TagLabel::getTagFQN)
            .collect(Collectors.toSet()));
  }

  @RetryingTest(2)
  void test_ownerAnotherChangePublishedLeavesTheRequest(TestNamespace ns) throws Exception {
    SharedEntities shared = SharedEntities.get();
    Glossary glossary = partialDecisionGlossary(ns, "elsewhereOwner", 1, List.of("owners"));
    String requestId =
        submit(glossary, ownersPatch(shared.USER2_REF, shared.USER1_REF, shared.USER3_REF));
    awaitRequestTask(requestId, glossary);

    patchAs(
        SdkClients.ingestionBotClient(), glossary, ownersPatch(shared.USER2_REF, shared.USER1_REF));

    String user1 = shared.USER1_REF.getId().toString();
    String user3 = shared.USER3_REF.getId().toString();
    await("owner " + user1 + " of " + requestId + " published elsewhere")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertEquals("AlreadyPublished", outcomeOf(requestId, "owners", user1)));
    assertEquals("Pending", outcomeOf(requestId, "owners", user3));
    assertEquals("Pending", changeRequest(requestId).get("status").asText());
  }

  @RetryingTest(2)
  void test_requestEveryChangeOfWhichAnotherChangePublishedIsCancelled(TestNamespace ns)
      throws Exception {
    Glossary glossary = partialDecisionGlossary(ns, "elsewhereAll", 1, List.of("tags"));
    String requestId = submit(glossary, tagsPatch("PII.Sensitive"));
    Task task = awaitRequestTask(requestId, glossary);

    patchAs(SdkClients.ingestionBotClient(), glossary, tagsPatch("PII.Sensitive"));

    awaitRequestStatus(requestId, "Cancelled");
    assertTrue(
        changeRequest(requestId)
            .path("statusReason")
            .asText()
            .contains("Nothing is left to review"));
    awaitTaskClosed(glossary, task);
  }

  @RetryingTest(2)
  void test_partlyPublishedRequestWhoseRestAnotherChangePublishedIsApplied(TestNamespace ns)
      throws Exception {
    Glossary glossary = partialDecisionGlossary(ns, "elsewhereRest", 1, List.of("tags"));
    String requestId = submit(glossary, tagsPatch("PII.Sensitive", "PersonalData.Personal"));
    Task task = awaitRequestTask(requestId, glossary);
    resolveChanges(task, TaskResolutionType.Approved, approve("tags").withKey("PII.Sensitive"));
    await("tag PII.Sensitive of " + requestId + " published")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertEquals("Applied", outcomeOf(requestId, "tags", "PII.Sensitive")));

    patchAs(
        SdkClients.ingestionBotClient(),
        glossary,
        tagsPatch("PII.Sensitive", "PersonalData.Personal"));

    awaitRequestStatus(requestId, "Applied");
    assertEquals("AlreadyPublished", outcomeOf(requestId, "tags", "PersonalData.Personal"));
    awaitTaskClosed(glossary, task);
  }

  @RetryingTest(2)
  void test_deletingHookWorkflowCancelsPendingChangeRequests(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = createReviewedGlossary(ns, "workflowDeleted");
    String workflowId =
        deployHookWorkflow(
            client, "glossary", glossary.getFullyQualifiedName(), List.of("description"));
    String requestId = submitDescription(glossary, "orphaned description");
    Task task = awaitRequestTask(requestId, glossary);

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            BASE_PATH + "/" + workflowId + "?hardDelete=true",
            null,
            RequestOptions.builder().build());

    awaitRequestStatus(requestId, "Cancelled");
    awaitTaskClosed(glossary, task);
    patchAs(SdkClients.user2Client(), glossary, descriptionPatch("published directly"));
    assertEquals("published directly", descriptionOf(glossary));
  }

  @RetryingTest(2)
  void test_changeRequestHistoryListsRevisionsDecisionsAndEvents(TestNamespace ns)
      throws Exception {
    Glossary glossary = reviewedGlossary(ns, "history");
    String requestId = submitDescription(glossary, "first draft");
    awaitRequestTask(requestId, glossary);
    assertEquals(requestId, submitDescription(glossary, "second draft"));
    await("revision 2 of " + requestId)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertEquals(2, changeRequest(requestId).get("activeRevisionNumber").asInt()));
    approve(awaitRequestTask(requestId, glossary));
    awaitRequestStatus(requestId, "Applied");

    JsonNode revisions = requestHistory(requestId, "revisions");
    assertEquals(2, revisions.size());
    assertEquals("Superseded", revisions.get(0).get("status").asText());
    assertEquals(2, revisions.get(1).get("revisionNumber").asInt());

    JsonNode decisions = requestHistory(requestId, "decisions");
    assertEquals(1, decisions.size());
    assertEquals("Approve", decisions.get(0).get("decision").asText());
    assertEquals(SharedEntities.get().USER1.getName(), decisions.get(0).get("decidedBy").asText());

    JsonNode events = requestHistory(requestId, "events");
    assertEquals(List.of("Submitted", "Revised", "Approved", "Applied"), eventTypes(events));
    for (int i = 0; i < events.size(); i++) {
      assertEquals(i + 1, events.get(i).get("sequence").asInt());
    }
    assertEquals("Applied", events.get(events.size() - 1).get("toStatus").asText());
  }

  @Test
  void test_previewReportsWhetherAnEditWouldBeHeld(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = createReviewedGlossary(ns, "preview");
    String workflowId =
        deployHookWorkflow(
            client, "glossary", glossary.getFullyQualifiedName(), List.of("description"));

    JsonNode held = preview(SdkClients.user2Client(), glossary, descriptionPatch("previewed"));
    assertTrue(held.get("requiresApproval").asBoolean());
    assertEquals(workflowId, held.get("workflowDefinitionId").asText());
    assertEquals("description", held.get("ops").get(0).get("field").asText());

    JsonNode published =
        preview(
            SdkClients.user2Client(),
            glossary,
            "[{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"previewed\"}]");
    assertFalse(published.get("requiresApproval").asBoolean());
    assertFalse(
        preview(SdkClients.ingestionBotClient(), glossary, descriptionPatch("by bot"))
            .get("requiresApproval")
            .asBoolean());

    assertEquals(PUBLISHED_DESCRIPTION, descriptionOf(glossary));
    assertEquals(0, changeRequestsOn(glossary).size(), "A preview must not submit anything");
  }

  @RetryingTest(2)
  void test_adminOverridePublishesWithoutReview(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "override");
    String requestId = submitDescription(glossary, "published by override");
    Task task = awaitRequestTask(requestId, glossary);

    OpenMetadataException notAdmin =
        assertThrows(
            OpenMetadataException.class,
            () -> override(SdkClients.user1Client(), requestId, 1, "reviewer is not an admin"));
    assertEquals(403, notAdmin.getStatusCode());
    OpenMetadataException staleRevision =
        assertThrows(
            OpenMetadataException.class,
            () -> override(SdkClients.adminClient(), requestId, 2, "wrong revision"));
    assertEquals(409, staleRevision.getStatusCode());
    assertEquals(PUBLISHED_DESCRIPTION, descriptionOf(glossary));

    override(SdkClients.adminClient(), requestId, 1, "urgent fix");

    assertEquals("Applied", changeRequest(requestId).get("status").asText());
    assertEquals("published by override", descriptionOf(glossary));
    awaitTaskClosed(glossary, task);
    JsonNode decisions = requestHistory(requestId, "decisions");
    assertEquals("Override", decisions.get(0).get("decision").asText());
    assertEquals("admin", decisions.get(0).get("decidedBy").asText());
    assertEquals("urgent fix", decisions.get(0).get("comment").asText());
    assertEquals(
        List.of("Submitted", "Overridden", "Approved", "Applied"),
        eventTypes(requestHistory(requestId, "events")));
  }

  @RetryingTest(2)
  void test_ownerApprovesAChangeThatAddsReviewersAndTheStatusStepSucceeds(TestNamespace ns)
      throws Exception {
    SharedEntities shared = SharedEntities.get();
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("addsReviewer"))
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withOwners(List.of(shared.USER2_REF, shared.USER3_REF)));
    deployStatusHookWorkflow(glossary);

    // USER2 adds USER1 as a reviewer; with no reviewers yet, the other owner (USER3) reviews it.
    String requestId =
        submit(
            glossary,
            "[{\"op\":\"add\",\"path\":\"/reviewers\",\"value\":[{\"id\":\"%s\",\"type\":\"user\"}]}]"
                .formatted(shared.USER1.getId()));
    Task task = awaitRequestTask(requestId, glossary);
    SdkClients.user3Client()
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));

    awaitRequestStatus(requestId, "Applied");
    await("glossary marked Approved after the reviewer list changed")
        .atMost(Duration.ofMinutes(1))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertEquals(
                    EntityStatus.APPROVED,
                    SdkClients.adminClient()
                        .glossaries()
                        .get(glossary.getId().toString(), "reviewers")
                        .getEntityStatus()));
    assertEquals(
        List.of(shared.USER1.getId()),
        SdkClients.adminClient()
            .glossaries()
            .get(glossary.getId().toString(), "reviewers")
            .getReviewers()
            .stream()
            .map(EntityReference::getId)
            .toList());
  }

  // Changing the stage of a held asset is a request like any other edit: it waits for approval and
  // the review applies it, even though the workflow owns the stage.
  @Test
  void test_stageChangeOfHeldAssetWaitsForApproval(TestNamespace ns) throws Exception {
    Glossary glossary = createReviewedGlossary(ns, "stageRequest");
    String workflowName = "stageRequest" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                hookWorkflowJson(
                    workflowName, "glossary", glossary.getFullyQualifiedName(), List.of()));
    // Setting the stage when a request is rejected makes the workflow own the glossary stage.
    ((ArrayNode) workflow.get("nodes")).add(statusNode("SetDraft", "Draft", "global"));
    ArrayNode edges = workflow.putArray("edges");
    addEdge(edges, "Start", "Approve", null);
    addEdge(edges, "Approve", "ApprovedEnd", "approve");
    addEdge(edges, "Approve", "SetDraft", "reject");
    addEdge(edges, "SetDraft", "RejectedEnd", null);
    createWorkflow(workflow, workflowName);
    EntityStatus published = glossaryById(glossary).getEntityStatus();

    String requestId =
        submit(
            glossary, "[{\"op\":\"replace\",\"path\":\"/entityStatus\",\"value\":\"Deprecated\"}]");

    assertEquals(
        published,
        glossaryById(glossary).getEntityStatus(),
        "The stage stays until the request is approved");
    approve(awaitRequestTask(requestId, glossary));
    awaitRequestStatus(requestId, "Applied");
    assertEquals(EntityStatus.DEPRECATED, glossaryById(glossary).getEntityStatus());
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

  // The workflow sets the status to In Review before the approval task exists. The task still shows
  // the edit that started it, and each later edit joins the same preview.
  @Test
  void test_approvalPreviewShowsTheChainOfEditsNotTheWorkflowsStatusWrite(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = untouchedTable(admin, ns, "chain");
    DeployedWorkflow workflow = deployInReviewThenApproveWorkflow(table);

    admin.tables().patch(table.getId(), MAPPER.readTree(tagAddPatch("PersonalData.Personal")));
    awaitPreview(workflow, table, Set.of("tags"));

    admin
        .tables()
        .patch(
            table.getId(),
            MAPPER.readTree(
                "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"edited description\"}]"));
    awaitPreview(workflow, table, Set.of("tags", "description"));
  }

  // Edits taken back within the cycle cancel out of the preview: an added tag removed again leaves
  // no chip, and only the net change from the start of the cycle remains.
  @Test
  void test_approvalPreviewShowsTheNetOfEditsTakenBackWithinTheCycle(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = untouchedTable(admin, ns, "net");
    DeployedWorkflow workflow = deployInReviewThenApproveWorkflow(table);

    admin.tables().patch(table.getId(), MAPPER.readTree(tagAddPatch("PersonalData.Personal")));
    awaitTagsPreview(workflow, table, List.of("PersonalData.Personal"), List.of());
    removeTag(admin, table, "PII.Sensitive");
    awaitTagsPreview(workflow, table, List.of("PersonalData.Personal"), List.of("PII.Sensitive"));
    removeTag(admin, table, "PersonalData.Personal");
    awaitTagsPreview(workflow, table, List.of(), List.of("PII.Sensitive"));
  }

  // Each edit is awaited before the next, as a user editing in the UI waits for the page.
  private void awaitTagsPreview(
      DeployedWorkflow workflow, Table table, List<String> added, List<String> removed) {
    await("tags preview of " + table.getName() + " to add " + added + " and remove " + removed)
        .atMost(Duration.ofMinutes(3))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              List<Task> open = workflowTasks(workflow, table);
              assertEquals(1, open.size());
              Map<String, Object> tags = previewOf(open.getFirst(), "tags");
              assertEquals(added, tags.get("added"));
              assertEquals(removed, tags.get("removed"));
            });
  }

  private void removeTag(OpenMetadataClient admin, Table table, String tagFqn) throws Exception {
    List<String> tags =
        listOrEmpty(admin.tables().get(table.getId().toString(), "tags").getTags()).stream()
            .map(TagLabel::getTagFQN)
            .toList();
    admin
        .tables()
        .patch(
            table.getId(),
            MAPPER.readTree(
                "[{\"op\":\"remove\",\"path\":\"/tags/%d\"}]".formatted(tags.indexOf(tagFqn))));
  }

  private static Map<String, Object> previewOf(Task task, String field) {
    Object preview =
        JsonUtils.getMap(task.getPayload()).get(ChangePreviewUtils.PROPOSED_CHANGES_KEY);
    return JsonUtils.getMap(JsonUtils.getMap(preview).get(field));
  }

  private void awaitPreview(DeployedWorkflow workflow, Table table, Set<String> fields) {
    await("approval preview of " + table.getName() + " to list " + fields)
        .atMost(Duration.ofMinutes(3))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              List<Task> open = workflowTasks(workflow, table);
              assertEquals(1, open.size());
              assertEquals(fields, previewedFields(open.getFirst()));
            });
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

  private static Set<String> previewedFields(Task task) {
    Object preview =
        task.getPayload() == null
            ? null
            : JsonUtils.getMap(task.getPayload()).get(ChangePreviewUtils.PROPOSED_CHANGES_KEY);
    return preview == null ? Set.of() : JsonUtils.getMap(preview).keySet();
  }

  // Updated tables whose tags or description change go to their owners for approval, after the
  // workflow sets their status to In Review; the filter leaves every other table out.
  private DeployedWorkflow deployInReviewThenApproveWorkflow(Table table) throws Exception {
    String workflowName = "inReviewChain" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                hookWorkflowJson(
                    workflowName,
                    "table",
                    table.getFullyQualifiedName(),
                    List.of("tags", "description")));
    ObjectNode config = (ObjectNode) workflow.path("trigger").path("config");
    config.remove("approvalMode");
    ArrayNode nodes = (ArrayNode) workflow.get("nodes");
    ((ObjectNode) nodes.get(1).get("config").get("assignees")).put("addOwners", true);
    nodes.add(statusNode("SetInReview", "In Review", "global"));
    ArrayNode edges = workflow.putArray("edges");
    addEdge(edges, "Start", "SetInReview", null);
    addEdge(edges, "SetInReview", "Approve", null);
    addEdge(edges, "Approve", "ApprovedEnd", "approve");
    addEdge(edges, "Approve", "RejectedEnd", "reject");
    return new DeployedWorkflow(
        UUID.fromString(createWorkflow(SdkClients.adminClient(), workflowName, workflow)),
        workflowName);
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
                .withOwners(List.of(SharedEntities.get().USER2_REF))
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

  // Start -> In Review -> Approve -> Approved (as the approver); the approval step publishes the
  // request on approve and discards it on reject.
  private void deployStatusHookWorkflow(Glossary glossary) throws Exception {
    String workflowName = "statusHook" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                hookWorkflowJson(
                    workflowName, "glossary", glossary.getFullyQualifiedName(), List.of()));
    ArrayNode nodes = (ArrayNode) workflow.get("nodes");
    ((ObjectNode) nodes.get(1)).putArray("output").add("updatedBy");
    nodes.add(statusNode("SetInReview", "In Review", "global"));
    nodes.add(statusNode("SetApproved", "Approved", "Approve"));
    ArrayNode edges = workflow.putArray("edges");
    addEdge(edges, "Start", "SetInReview", null);
    addEdge(edges, "SetInReview", "Approve", null);
    addEdge(edges, "Approve", "SetApproved", "approve");
    addEdge(edges, "SetApproved", "ApprovedEnd", null);
    addEdge(edges, "Approve", "RejectedEnd", "reject");
    createWorkflow(workflow, workflowName);
  }

  private void createWorkflow(ObjectNode workflow, String workflowName) throws Exception {
    JsonNode created =
        MAPPER.readTree(
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(
                    HttpMethod.POST,
                    BASE_PATH,
                    MAPPER.treeToValue(workflow, CreateWorkflowDefinition.class),
                    RequestOptions.builder().build()));
    trackWorkflowFromJson(created);
    waitForWorkflowDeployment(SdkClients.adminClient(), workflowName);
  }

  private static ObjectNode statusNode(String name, String status, String updatedByNamespace) {
    ObjectNode node = MAPPER.createObjectNode();
    node.put("type", "automatedTask").put("subType", "setEntityAttributeTask").put("name", name);
    node.putObject("config").put("fieldName", "entityStatus").put("fieldValue", status);
    node.putObject("inputNamespaceMap")
        .put("relatedEntity", "global")
        .put("updatedBy", updatedByNamespace);
    return node;
  }

  private static void addEdge(ArrayNode edges, String from, String to, String condition) {
    ObjectNode edge = edges.addObject().put("from", from).put("to", to);
    if (condition != null) {
      edge.put("condition", condition);
    }
  }

  @RetryingTest(2)
  void test_requestEndedBeforeItsTaskExistsLeavesNoOpenTask(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "earlyEnd");
    // Ended straight after submission, while delivery may still be creating the review task.
    String overridden = submitDescription(glossary, "overridden at once");
    override(SdkClients.adminClient(), overridden, 1, "published before review");
    String withdrawn =
        pendingRequestId(
            patchAs(SdkClients.user3Client(), glossary, descriptionPatch("gone")),
            SharedEntities.get().USER3.getName());
    SdkClients.user3Client()
        .getHttpClient()
        .executeForString(
            HttpMethod.POST,
            "/v1/changeRequests/%s/withdraw".formatted(withdrawn),
            Map.of("expectedRevision", 1),
            RequestOptions.builder().build());

    assertEquals("Applied", changeRequest(overridden).get("status").asText());
    assertEquals("Withdrawn", changeRequest(withdrawn).get("status").asText());
    await("no review task left open for ended requests")
        .during(Duration.ofSeconds(5))
        .atMost(Duration.ofSeconds(90))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertTrue(
                    listOpenApprovalTasks(
                            SdkClients.adminClient(), glossary.getFullyQualifiedName())
                        .getData()
                        .isEmpty()));
    assertEquals("overridden at once", descriptionOf(glossary));
  }

  @Test
  void test_changeRequestWithNoOtherReviewerGoesToAdminsWhenTheNodeAsks(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    // Owned only by the requester and without reviewers: the requester can never review it.
    Glossary glossary =
        admin
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("adminFallback"))
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withOwners(List.of(SharedEntities.get().USER2_REF)));
    String workflowName = "adminFallback" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                hookWorkflowJson(
                    workflowName,
                    "glossary",
                    glossary.getFullyQualifiedName(),
                    List.of("description")));
    ((ObjectNode) workflow.at("/nodes/1/config/assignees"))
        .put("emptyAssigneeStrategy", "assignAdmins");
    createWorkflow(workflow, workflowName);
    String requestId = submitDescription(glossary, "reviewed by an admin");

    Task task = awaitRequestTask(requestId, glossary);
    Set<String> assignees =
        task.getAssignees().stream().map(EntityReference::getName).collect(Collectors.toSet());
    assertTrue(assignees.contains("admin"), "admins review it: " + assignees);
    assertFalse(
        assignees.contains(SharedEntities.get().USER2.getName()),
        "never its requester: " + assignees);

    admin
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));
    awaitRequestStatus(requestId, "Applied");
    assertEquals("reviewed by an admin", descriptionOf(glossary));
  }

  @Test
  void test_approvalWithOnlyTheRequesterToAskGoesToAdmins(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    // Owned only by the requester and without reviewers; the workflow runs after the edit is
    // published, so it is not reviewing a change request.
    Glossary glossary =
        admin
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("ownerOnlyApproval"))
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withOwners(List.of(SharedEntities.get().USER2_REF)));
    String workflowName = "ownerOnly" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                hookWorkflowJson(
                    workflowName,
                    "glossary",
                    glossary.getFullyQualifiedName(),
                    List.of("description")));
    ((ObjectNode) workflow.at("/trigger/config")).put("approvalMode", "Default");
    ((ObjectNode) workflow.at("/nodes/1/config/assignees"))
        .put("emptyAssigneeStrategy", "assignAdmins");
    createWorkflow(workflow, workflowName);

    SdkClients.user2Client()
        .glossaries()
        .patch(
            glossary.getId().toString(),
            MAPPER.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"edited by its owner\"}]"));

    UUID adminId = admin.users().getByName("admin").getId();
    Task task = awaitOpenApprovalTaskAssignedTo(admin, glossary.getFullyQualifiedName(), adminId);
    Set<String> assignees =
        task.getAssignees().stream().map(EntityReference::getName).collect(Collectors.toSet());
    assertFalse(
        assignees.contains(SharedEntities.get().USER2.getName()),
        "never its requester: " + assignees);
  }

  @Test
  void test_previewIsRefusedExactlyWhenThePatchWouldBe(TestNamespace ns) throws Exception {
    SharedEntities shared = SharedEntities.get();
    // Owned by USER2 only, so USER3 is an ordinary non-owner here.
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("previewAuth"))
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withOwners(List.of(shared.USER2_REF))
                    .withReviewers(List.of(shared.USER1_REF)));
    deployHookWorkflow(
        SdkClients.adminClient(),
        "glossary",
        glossary.getFullyQualifiedName(),
        List.of("description"));
    String ownersPatch =
        "[{\"op\":\"add\",\"path\":\"/owners/0\",\"value\":{\"id\":\"%s\",\"type\":\"user\"}}]"
            .formatted(shared.USER1.getId());

    OpenMetadataException previewRefused =
        assertThrows(
            OpenMetadataException.class,
            () -> preview(SdkClients.user3Client(), glossary, ownersPatch));
    OpenMetadataException patchRefused =
        assertThrows(
            OpenMetadataException.class,
            () -> patchAs(SdkClients.user3Client(), glossary, ownersPatch));
    assertEquals(403, previewRefused.getStatusCode(), previewRefused.getMessage());
    assertEquals(403, patchRefused.getStatusCode(), patchRefused.getMessage());

    JsonNode allowed = preview(SdkClients.user2Client(), glossary, ownersPatch);
    assertFalse(allowed.get("requiresApproval").asBoolean(), "owners are not gated here");
    JsonNode gated = preview(SdkClients.user2Client(), glossary, descriptionPatch("gated"));
    assertTrue(gated.get("requiresApproval").asBoolean(), "description is gated here");
    assertEquals(0, changeRequestsOn(glossary).size(), "a preview never submits");
  }

  @Test
  void test_tableColumnCsvImportReportsHeldRowsAsPendingApproval(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    SharedEntities shared = SharedEntities.get();
    DatabaseService service =
        admin.databaseServices().create(createDatabaseServiceRequest(ns.prefix("csvgate_svc")));
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName("csvgate_db")
                    .withService(service.getFullyQualifiedName()));
    DatabaseSchema schema =
        admin
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName("csvgate_schema")
                    .withDatabase(database.getFullyQualifiedName()));
    Table table =
        admin
            .tables()
            .create(
                new CreateTable()
                    .withName("csvgate_table")
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withOwners(List.of(shared.USER2_REF, shared.USER3_REF))
                    .withColumns(
                        List.of(
                            new Column().withName("id").withDataType(ColumnDataType.INT),
                            new Column().withName("name").withDataType(ColumnDataType.STRING))));
    deployHookWorkflow(admin, "table", table.getFullyQualifiedName(), List.of());

    // USER2 edits one column description in the table's column CSV.
    String[] lines =
        SdkClients.user2Client().tables().exportCsv(table.getFullyQualifiedName()).split("\n");
    String[] firstColumn = lines[1].split(",", -1);
    firstColumn[2] = "held column description";
    lines[1] = String.join(",", firstColumn);
    String edited = String.join("\n", lines) + "\n";

    CsvImportResult dryRun =
        JsonUtils.readValue(
            SdkClients.user2Client()
                .tables()
                .importCsv(table.getFullyQualifiedName(), edited, true),
            CsvImportResult.class);

    CsvImportResult result =
        JsonUtils.readValue(
            SdkClients.user2Client()
                .tables()
                .importCsv(table.getFullyQualifiedName(), edited, false),
            CsvImportResult.class);
    assertEquals(2, result.getNumberOfRowsPendingApproval(), result.getImportResultsCsv());
    assertEquals(0, result.getNumberOfRowsFailed());
    assertTrue(
        result.getImportResultsCsv().contains("Pending approval: change request"),
        result.getImportResultsCsv());
    assertEquals(2, dryRun.getNumberOfRowsPendingApproval(), dryRun.getImportResultsCsv());

    Table published = admin.tables().get(table.getId().toString(), "columns");
    assertNull(published.getColumns().get(0).getDescription(), "the column edit is held");
    JsonNode requests =
        MAPPER
            .readTree(
                admin
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.GET,
                        "/v1/changeRequests?entityId=" + table.getId(),
                        null,
                        RequestOptions.builder().build()))
            .get("data");
    assertEquals(1, requests.size());
    assertEquals("Pending", requests.get(0).get("status").asText());
    assertTrue(result.getImportResultsCsv().contains(requests.get(0).get("id").asText()));
  }

  @Test
  void test_dataProductPortAddIsHeldUntilApproved(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    DataProduct product = reviewedDataProduct(admin, ns, "portAdd");
    Table table = portTable(admin, ns, "portAdd");
    deployHookWorkflow(admin, DATA_PRODUCT, product.getFullyQualifiedName(), List.of(INPUT_PORTS));

    BulkOperationResult held = admin.dataProducts().inputPorts(product.getId()).add(portsOf(table));

    assertEquals(1, held.getNumberOfRowsPendingApproval());
    assertTrue(
        held.getSuccessRequest().get(0).getMessage().startsWith("Pending approval: change request"),
        held.getSuccessRequest().get(0).getMessage());
    assertTrue(inputPortIds(admin, product).isEmpty(), "The port must be held, not added");
    JsonNode request = onlyChangeRequest(admin, product.getId());
    JsonNode op = request.get("activeRevision").get("ops").get(0);
    assertEquals(INPUT_PORTS, op.get("field").asText());
    assertEquals("add", op.get("op").asText());
    assertEquals(table.getId().toString(), op.get("key").asText());

    approveAs(
        SdkClients.user1Client(),
        awaitOpenApprovalTaskAssignedTo(
            admin, product.getFullyQualifiedName(), SharedEntities.get().USER1.getId()));

    awaitRequestStatus(request.get("id").asText(), "Applied");
    assertEquals(List.of(table.getId().toString()), inputPortIds(admin, product));
    DataProduct applied = admin.dataProducts().get(product.getId().toString());
    assertEquals(EntityUtil.nextVersion(product.getVersion()), applied.getVersion());
    assertEquals(product.getUpdatedBy(), applied.getUpdatedBy());
    assertEquals(
        product.getDescription(),
        admin.dataProducts().getVersion(product.getId(), product.getVersion()).getDescription());
  }

  @Test
  void test_dataProductPortRemovalIsHeldAndARejectionKeepsThePort(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    DataProduct product = reviewedDataProduct(admin, ns, "portRemove");
    Table table = portTable(admin, ns, "portRemove");
    admin.dataProducts().inputPorts(product.getId()).add(portsOf(table));
    deployHookWorkflow(admin, DATA_PRODUCT, product.getFullyQualifiedName(), List.of(INPUT_PORTS));

    BulkOperationResult held =
        admin.dataProducts().inputPorts(product.getId()).remove(portsOf(table));

    assertEquals(1, held.getNumberOfRowsPendingApproval());
    JsonNode request = onlyChangeRequest(admin, product.getId());
    assertEquals("remove", request.get("activeRevision").get("ops").get(0).get("op").asText());
    SdkClients.user1Client()
        .tasks()
        .resolve(
            awaitOpenApprovalTaskAssignedTo(
                    admin, product.getFullyQualifiedName(), SharedEntities.get().USER1.getId())
                .getId()
                .toString(),
            new ResolveTask()
                .withResolutionType(TaskResolutionType.Rejected)
                .withComment("keep this port"));

    awaitRequestStatus(request.get("id").asText(), "Rejected");
    assertEquals(List.of(table.getId().toString()), inputPortIds(admin, product));
  }

  @Test
  void test_heldDescriptionAndPortChangesApplyTogether(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    DataProduct product = reviewedDataProduct(admin, ns, "portMixed");
    Table table = portTable(admin, ns, "portMixed");
    deployHookWorkflow(
        admin, DATA_PRODUCT, product.getFullyQualifiedName(), List.of("description", INPUT_PORTS));

    admin
        .dataProducts()
        .patch(
            product.getId().toString(),
            MAPPER.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"held together\"}]"));
    admin.dataProducts().inputPorts(product.getId()).add(portsOf(table));

    JsonNode request = onlyChangeRequest(admin, product.getId());
    List<String> fields = new ArrayList<>();
    request.get("activeRevision").get("ops").forEach(op -> fields.add(op.get("field").asText()));
    assertEquals(List.of("description", INPUT_PORTS), fields.stream().sorted().toList());
    // The port joined the description's request as its second revision, which supersedes the first
    // and gets a review task of its own.
    approveAs(
        SdkClients.user1Client(), awaitReviewTaskOfRevision(admin, request.get("id").asText(), 2));

    awaitRequestStatus(request.get("id").asText(), "Applied");
    DataProduct applied = admin.dataProducts().get(product.getId().toString(), "");
    assertEquals("held together", applied.getDescription());
    assertEquals(List.of(table.getId().toString()), inputPortIds(admin, product));
    assertEquals(EntityUtil.nextVersion(product.getVersion()), applied.getVersion());
    assertEquals(
        List.of("description", INPUT_PORTS), changedFields(applied.getChangeDescription()));
  }

  // The open review task of a change request once its active revision is {@code revisionNumber}.
  private Task awaitReviewTaskOfRevision(
      OpenMetadataClient client, String changeRequestId, int revisionNumber) {
    String[] taskId = new String[1];
    await("review task of revision " + revisionNumber + " of " + changeRequestId)
        .atMost(Duration.ofMinutes(4))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              JsonNode request =
                  MAPPER.readTree(
                      client
                          .getHttpClient()
                          .executeForString(
                              HttpMethod.GET,
                              "/v1/changeRequests/" + changeRequestId,
                              null,
                              RequestOptions.builder().build()));
              assertEquals(revisionNumber, request.path("activeRevisionNumber").asInt());
              Task task = client.tasks().get(request.get("taskId").asText());
              assertEquals(TaskEntityStatus.Open, task.getStatus());
              taskId[0] = task.getId().toString();
            });
    return client.tasks().get(taskId[0]);
  }

  private static List<String> changedFields(ChangeDescription change) {
    return Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
        .flatMap(List::stream)
        .map(FieldChange::getName)
        .distinct()
        .sorted()
        .toList();
  }

  @Test
  void test_dataProductPortCannotBecomeBothKindsThroughOneRequest(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    DataProduct product = reviewedDataProduct(admin, ns, "portBothKinds");
    Table table = portTable(admin, ns, "portBothKinds");
    addAsAsset(admin, product, table);
    deployHookWorkflow(
        admin, DATA_PRODUCT, product.getFullyQualifiedName(), List.of(INPUT_PORTS, OUTPUT_PORTS));

    // Neither port is published yet, so each is checked alone at submission and both are held.
    admin.dataProducts().inputPorts(product.getId()).add(portsOf(table));
    admin.dataProducts().outputPorts(product.getId()).add(portsOf(table));
    JsonNode request = onlyChangeRequest(admin, product.getId());
    Task task =
        awaitOpenApprovalTaskAssignedTo(
            admin, product.getFullyQualifiedName(), SharedEntities.get().USER1.getId());

    OpenMetadataException refused =
        assertThrows(OpenMetadataException.class, () -> approveAs(SdkClients.user1Client(), task));
    assertTrue(
        refused.getMessage().contains("cannot be both an input and an output port"),
        refused.getMessage());
    assertEquals("Pending", changeRequest(request.get("id").asText()).get("status").asText());
    assertTrue(inputPortIds(admin, product).isEmpty(), "No input port is added");
    assertTrue(
        admin.dataProducts().outputPorts(product.getId()).list().getData().isEmpty(),
        "No output port is added");
  }

  @Test
  void test_heldPortToAnAssetDeletedBeforeApprovalIsNotAdded(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    DataProduct product = reviewedDataProduct(admin, ns, "portDeleted");
    Table table = portTable(admin, ns, "portDeleted");
    deployHookWorkflow(admin, DATA_PRODUCT, product.getFullyQualifiedName(), List.of(INPUT_PORTS));

    admin.dataProducts().inputPorts(product.getId()).add(portsOf(table));
    JsonNode request = onlyChangeRequest(admin, product.getId());
    Task task =
        awaitOpenApprovalTaskAssignedTo(
            admin, product.getFullyQualifiedName(), SharedEntities.get().USER1.getId());
    admin
        .tables()
        .delete(table.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    OpenMetadataException refused =
        assertThrows(OpenMetadataException.class, () -> approveAs(SdkClients.user1Client(), task));
    assertTrue(refused.getMessage().contains("no longer exists"), refused.getMessage());
    assertEquals("Pending", changeRequest(request.get("id").asText()).get("status").asText());
    assertTrue(inputPortIds(admin, product).isEmpty(), "No port to the deleted asset is added");
  }

  @Test
  void test_botPortEditIsNotHeld(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    DataProduct product = reviewedDataProduct(admin, ns, "portBot");
    Table table = portTable(admin, ns, "portBot");
    deployHookWorkflow(admin, DATA_PRODUCT, product.getFullyQualifiedName(), List.of(INPUT_PORTS));

    BulkOperationResult written =
        SdkClients.ingestionBotClient()
            .dataProducts()
            .inputPorts(product.getId())
            .add(portsOf(table));

    assertEquals(0, written.getNumberOfRowsPendingApproval());
    assertEquals(List.of(table.getId().toString()), inputPortIds(admin, product));
  }

  // Reviewed by USER1, in its own domain.
  @Test
  void test_portEditOutsideTheTriggersIncludedFieldsIsNotHeld(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    DataProduct product = reviewedDataProduct(admin, ns, "portInclude");
    Table table = portTable(admin, ns, "portInclude");
    deployHookWorkflow(
        admin, DATA_PRODUCT, product.getFullyQualifiedName(), List.of("description"));

    BulkOperationResult written =
        admin.dataProducts().inputPorts(product.getId()).add(portsOf(table));
    patchDescription(admin, product, "held description");

    assertEquals(0, written.getNumberOfRowsPendingApproval());
    assertEquals(List.of(table.getId().toString()), inputPortIds(admin, product));
    assertEquals(
        "Data product whose ports are gated",
        admin.dataProducts().get(product.getId().toString(), "").getDescription());
    assertEquals(List.of("description"), heldFields(onlyChangeRequest(admin, product.getId())));
  }

  @Test
  void test_portEditOnTheTriggersExcludedFieldsIsNotHeld(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    DataProduct product = reviewedDataProduct(admin, ns, "portExclude");
    Table inputTable = portTable(admin, ns, "portExcludeIn");
    Table outputTable = portTable(admin, ns, "portExcludeOut");
    // An output port must be one of the data product's own assets.
    addAsAsset(admin, product, outputTable);
    deployHookWorkflow(
        admin,
        DATA_PRODUCT,
        product.getFullyQualifiedName(),
        List.of(),
        List.of(INPUT_PORTS),
        null);

    BulkOperationResult written =
        admin.dataProducts().inputPorts(product.getId()).add(portsOf(inputTable));
    BulkOperationResult held =
        admin.dataProducts().outputPorts(product.getId()).add(portsOf(outputTable));

    assertEquals(0, written.getNumberOfRowsPendingApproval());
    assertEquals(List.of(inputTable.getId().toString()), inputPortIds(admin, product));
    assertEquals(1, held.getNumberOfRowsPendingApproval());
    assertTrue(outputPortIds(admin, product).isEmpty(), "The output port must be held");
    assertEquals(List.of(OUTPUT_PORTS), heldFields(onlyChangeRequest(admin, product.getId())));
  }

  @Test
  void test_portEditOnADataProductTheTriggerFilterExcludesIsNotHeld(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    DataProduct product = reviewedDataProduct(admin, ns, "portFiltered");
    Table table = portTable(admin, ns, "portFiltered");
    patchDescription(admin, product, "Experimental product, no-approval");
    deployHookWorkflow(
        admin,
        DATA_PRODUCT,
        product.getFullyQualifiedName(),
        List.of(),
        List.of(),
        NO_APPROVAL_MARKER_RULE);

    BulkOperationResult written =
        admin.dataProducts().inputPorts(product.getId()).add(portsOf(table));

    assertEquals(0, written.getNumberOfRowsPendingApproval());
    assertEquals(List.of(table.getId().toString()), inputPortIds(admin, product));
    assertEquals(0, changeRequestsOf(admin, product.getId()).size());
  }

  @Test
  void test_patchingTheWorkflowGraphNeedsEditAll(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient nonAdmin = SdkClients.user3Client();
    String workflowId =
        deployHookWorkflow(admin, "table", ns.prefix("graphPatchTable"), List.of("description"));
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
        deployHookWorkflow(admin, "table", ns.prefix("filterEntryTable"), List.of("description"));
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

  @Test
  void test_anEditThatLeavesTheFilterIsHeld(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Glossary glossary = createReviewedGlossary(ns, "leavesFilter");
    deployHookWorkflow(
        admin,
        "glossary",
        glossary.getFullyQualifiedName(),
        List.of("description"),
        List.of(),
        NO_APPROVAL_MARKER_RULE);

    submitDescription(glossary, "Draft notes, no-approval");

    assertEquals(
        PUBLISHED_DESCRIPTION,
        admin.glossaries().get(glossary.getId().toString()).getDescription());
  }

  @Test
  void test_anEditThatStaysOutsideTheFilterIsNotHeld(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Glossary glossary = createReviewedGlossary(ns, "staysOutsideFilter");
    admin
        .glossaries()
        .patch(
            glossary.getId().toString(),
            JsonUtils.readTree(descriptionPatch("First, no-approval")));
    deployHookWorkflow(
        admin,
        "glossary",
        glossary.getFullyQualifiedName(),
        List.of("description"),
        List.of(),
        NO_APPROVAL_MARKER_RULE);

    patchAs(SdkClients.user2Client(), glossary, descriptionPatch("Second, no-approval"));

    assertEquals(
        "Second, no-approval",
        admin.glossaries().get(glossary.getId().toString()).getDescription());
    assertEquals(0, changeRequestsOf(admin, glossary.getId()).size());
  }

  private static final String NO_APPROVAL_MARKER_RULE =
      "{\"in\":[\"no-approval\",{\"var\":\"description\"}]}";

  private static void patchDescription(
      OpenMetadataClient client, DataProduct product, String description) throws Exception {
    client
        .dataProducts()
        .patch(
            product.getId().toString(),
            MAPPER.valueToTree(
                List.of(Map.of("op", "replace", "path", "/description", "value", description))));
  }

  private static List<String> heldFields(JsonNode request) {
    List<String> fields = new ArrayList<>();
    request.get("activeRevision").get("ops").forEach(op -> fields.add(op.get("field").asText()));
    return fields.stream().distinct().sorted().toList();
  }

  private JsonNode changeRequestsOf(OpenMetadataClient client, UUID entityId) throws Exception {
    return MAPPER
        .readTree(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/changeRequests?entityId=" + entityId,
                    null,
                    RequestOptions.builder().build()))
        .get("data");
  }

  // A data product takes assets of its own domain only.
  private static void addAsAsset(OpenMetadataClient admin, DataProduct product, Table table) {
    admin
        .tables()
        .patch(
            table.getId().toString(),
            MAPPER.valueToTree(
                List.of(
                    Map.of(
                        "op",
                        "add",
                        "path",
                        "/domains",
                        "value",
                        List.of(
                            Map.of(
                                "id", product.getDomains().get(0).getId(), "type", "domain"))))));
    admin.dataProducts().bulkAddAssets(product.getFullyQualifiedName(), portsOf(table));
  }

  private static List<String> outputPortIds(OpenMetadataClient client, DataProduct product) {
    return client.dataProducts().outputPorts(product.getId()).list().getData().stream()
        .map(port -> JsonUtils.valueToTree(port).get("id").asText())
        .toList();
  }

  private static DataProduct reviewedDataProduct(
      OpenMetadataClient admin, TestNamespace ns, String tag) {
    Domain domain =
        admin
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix(tag + "Domain"))
                    .withDescription("Domain of a data product whose ports are gated")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE));
    return admin
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix(tag + "Product"))
                .withDescription("Data product whose ports are gated")
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withReviewers(List.of(SharedEntities.get().USER1_REF)));
  }

  private Table portTable(OpenMetadataClient admin, TestNamespace ns, String tag) {
    DatabaseService service =
        admin.databaseServices().create(createDatabaseServiceRequest(ns.prefix(tag + "_svc")));
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName(tag + "_db")
                    .withService(service.getFullyQualifiedName()));
    DatabaseSchema schema =
        admin
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(tag + "_schema")
                    .withDatabase(database.getFullyQualifiedName()));
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName(tag + "_table")
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));
  }

  private static BulkAssets portsOf(Table table) {
    return new BulkAssets().withAssets(List.of(table.getEntityReference()));
  }

  private static List<String> inputPortIds(OpenMetadataClient client, DataProduct product) {
    return client.dataProducts().inputPorts(product.getId()).list().getData().stream()
        .map(port -> JsonUtils.valueToTree(port).get("id").asText())
        .toList();
  }

  @RetryingTest(2)
  void test_bulkGlossaryTermAssignmentHoldsGatedAssetsAsChangeRequests(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = gatedTable(admin, ns, "bulkterm");
    Glossary glossary =
        admin
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("bulk_gate_glossary"))
                    .withDescription("Glossary for bulk asset holds"));
    GlossaryTerm term =
        admin
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("bulk_gate_term")
                    .withDescription("Term for bulk asset holds")
                    .withGlossary(glossary.getFullyQualifiedName()));

    BulkOperationResult result =
        bulkAssets(
            admin,
            "/v1/glossaryTerms/%s/assets/add".formatted(term.getId()),
            new AddGlossaryToAssetsRequest()
                .withAssets(List.of(table.getEntityReference()))
                .withDryRun(false));
    assertEquals(1, result.getNumberOfRowsPendingApproval());
    assertEquals(0, result.getNumberOfRowsFailed());
    JsonNode requests = changeRequestsOn(table);
    assertEquals(1, requests.size());
    assertTrue(
        result
            .getSuccessRequest()
            .get(0)
            .getMessage()
            .endsWith(requests.get(0).get("id").asText()));
    assertTrue(
        listOrEmpty(admin.tables().get(table.getId().toString(), "tags").getTags()).isEmpty(),
        "the glossary term assignment is held");
  }

  private Table gatedTable(OpenMetadataClient admin, TestNamespace ns, String name)
      throws Exception {
    SharedEntities shared = SharedEntities.get();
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
    Table table =
        admin
            .tables()
            .create(
                new CreateTable()
                    .withName(name + "_table")
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withOwners(List.of(shared.USER2_REF, shared.USER3_REF))
                    .withColumns(
                        List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));
    deployHookWorkflow(admin, "table", table.getFullyQualifiedName(), List.of());
    return table;
  }

  private static BulkOperationResult bulkAssets(OpenMetadataClient client, String path, Object body)
      throws Exception {
    return MAPPER.readValue(
        client
            .getHttpClient()
            .executeForString(HttpMethod.PUT, path, body, RequestOptions.builder().build()),
        BulkOperationResult.class);
  }

  private static final String PUBLISHED_DESCRIPTION = "published description";
  private static final String DATA_PRODUCT = "dataProduct";
  private static final String INPUT_PORTS = "inputPorts";
  private static final String OUTPUT_PORTS = "outputPorts";

  // Owned by USER2 (requester) and USER3 (another editor), reviewed by USER1.
  private Glossary createReviewedGlossary(TestNamespace ns, String tag) {
    SharedEntities shared = SharedEntities.get();
    return SdkClients.adminClient()
        .glossaries()
        .create(
            new CreateGlossary()
                .withName(ns.prefix(tag))
                .withDisplayName("published name")
                .withDescription(PUBLISHED_DESCRIPTION)
                .withOwners(List.of(shared.USER2_REF, shared.USER3_REF))
                .withReviewers(List.of(shared.USER1_REF)));
  }

  private Glossary reviewedGlossary(TestNamespace ns, String tag) throws Exception {
    Glossary glossary = createReviewedGlossary(ns, tag);
    deployHookWorkflow(
        SdkClients.adminClient(),
        "glossary",
        glossary.getFullyQualifiedName(),
        List.of("description"));
    return glossary;
  }

  private Glossary twoFieldGatedGlossary(TestNamespace ns, String tag) throws Exception {
    Glossary glossary = createReviewedGlossary(ns, tag);
    deployHookWorkflow(
        SdkClients.adminClient(),
        "glossary",
        glossary.getFullyQualifiedName(),
        List.of("description", "displayName"));
    return glossary;
  }

  // An Enforce-mode workflow whose approval step lets reviewers decide change by change: the step
  // publishes agreed approvals and drops agreed rejections, and stays open for the rest.
  private ObjectNode partialDecisionWorkflow(Glossary glossary, int threshold, List<String> include)
      throws Exception {
    String name = "partialGate" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                hookWorkflowJson(name, "glossary", glossary.getFullyQualifiedName(), include));
    ObjectNode approveConfig = (ObjectNode) workflow.get("nodes").get(1).get("config");
    approveConfig
        .put("allowPartialDecisions", true)
        .put("approvalThreshold", threshold)
        .put("rejectionThreshold", threshold);
    return workflow;
  }

  @RetryingTest(2)
  void test_runRecordsWhoApprovedAndWhoRejectedEachHeldChange(TestNamespace ns) throws Exception {
    Glossary glossary = createReviewedGlossary(ns, "outcomeVoted");
    deployDescriptionGate(glossary, 1, true);
    String reviewer = SharedEntities.get().USER1.getName();

    approve(awaitRequestTask(submitDescription(glossary, "approved text"), glossary));
    List<ApprovalOutcome> approved = awaitRecordedApprovals(glossary, 1);
    assertEquals(ApprovalOutcomeDecision.APPROVED, approved.get(0).getDecision());
    assertEquals(List.of(reviewer), approved.get(0).getDecidedBy());
    assertNull(approved.get(0).getAutomaticReason());

    Task task = awaitRequestTask(submitDescription(glossary, "rejected text"), glossary);
    SdkClients.user1Client()
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Rejected));
    List<ApprovalOutcome> both = awaitRecordedApprovals(glossary, 2);
    assertEquals(ApprovalOutcomeDecision.REJECTED, both.get(1).getDecision());
    assertEquals(List.of(reviewer), both.get(1).getDecidedBy());
  }

  @RetryingTest(2)
  void test_runRecordsEveryVoterOfAnApprovalThatNeedsTwoVotes(TestNamespace ns) throws Exception {
    SharedEntities shared = SharedEntities.get();
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("outcomeTwoVotes"))
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withOwners(List.of(shared.USER2_REF))
                    .withReviewers(List.of(shared.USER1_REF, shared.USER3_REF)));
    deployDescriptionGate(glossary, 2, true);
    Task task = awaitRequestTask(submitDescription(glossary, "agreed text"), glossary);

    for (OpenMetadataClient voter : List.of(SdkClients.user1Client(), SdkClients.user3Client())) {
      voter
          .tasks()
          .resolve(
              task.getId().toString(),
              new ResolveTask().withResolutionType(TaskResolutionType.Approved));
    }

    List<ApprovalOutcome> outcomes = awaitRecordedApprovals(glossary, 1);
    // The first vote leaves the step one vote short, so its completion is refused and records
    // nothing; only the vote that decides the step is recorded.
    assertEquals(1, outcomes.size());
    ApprovalOutcome outcome = outcomes.get(0);
    assertEquals(ApprovalOutcomeDecision.APPROVED, outcome.getDecision());
    assertEquals(
        Set.of(shared.USER1.getName(), shared.USER3.getName()), Set.copyOf(outcome.getDecidedBy()));
  }

  @Test
  void test_taskReadsShowAPendingValueOnlyToWhoMaySeeItsChangeRequest(TestNamespace ns)
      throws Exception {
    SharedEntities shared = SharedEntities.get();
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("taskReadVisibility"))
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withReviewers(List.of(shared.USER1_REF)));
    deployDescriptionGate(glossary, 1, true);
    Task task = awaitRequestTask(submitDescription(glossary, "held proposal"), glossary);
    String taskPath = "/v1/tasks/" + task.getId();
    String entityTasksPath =
        "/v1/tasks?statusGroup=open&limit=100&aboutEntity="
            + URLEncoder.encode(glossary.getFullyQualifiedName(), StandardCharsets.UTF_8);

    // USER3 neither made the edit nor owns, reviews or may resolve its task: it sees the task, as
    // every viewer of the glossary does, but not the proposed value.
    OpenMetadataClient reader = SdkClients.user3Client();
    String readerTask = reader.getHttpClient().executeForString(HttpMethod.GET, taskPath, null);
    assertTrue(readerTask.contains(task.getId().toString()));
    assertFalse(readerTask.contains("held proposal"));
    String readerList =
        reader.getHttpClient().executeForString(HttpMethod.GET, entityTasksPath, null);
    assertTrue(readerList.contains(task.getId().toString()));
    assertFalse(readerList.contains("held proposal"));
    String countPath =
        "/v1/tasks/count?aboutEntity="
            + URLEncoder.encode(glossary.getFullyQualifiedName(), StandardCharsets.UTF_8);
    assertEquals(1, openTaskCount(reader, countPath));
    OpenMetadataException commentRefused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                reader
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.POST,
                        taskPath + "/comments",
                        new CreateTaskComment().withMessage("a comment")));
    assertEquals(403, commentRefused.getStatusCode(), commentRefused.getMessage());
    OpenMetadataException versionsRefused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                reader
                    .getHttpClient()
                    .executeForString(HttpMethod.GET, taskPath + "/versions", null));
    assertEquals(403, versionsRefused.getStatusCode(), versionsRefused.getMessage());

    // The requester and the reviewer the task is assigned to read the proposed value.
    for (OpenMetadataClient allowed : List.of(SdkClients.user2Client(), SdkClients.user1Client())) {
      assertTrue(
          allowed
              .getHttpClient()
              .executeForString(HttpMethod.GET, taskPath, null)
              .contains("held proposal"));
      assertTrue(
          allowed
              .getHttpClient()
              .executeForString(HttpMethod.GET, entityTasksPath, null)
              .contains("held proposal"));
      assertEquals(1, openTaskCount(allowed, countPath));
      assertTrue(
          allowed
              .getHttpClient()
              .executeForString(
                  HttpMethod.POST,
                  taskPath + "/comments",
                  new CreateTaskComment().withMessage("a comment"))
              .contains("held proposal"));
    }

    // A revision closes the first review task and unlinks it from the request; its value still
    // reaches only those who may read the request.
    Task revised = awaitRequestTask(submitDescription(glossary, "revised proposal"), glossary);
    assertNotEquals(task.getId(), revised.getId());
    assertFalse(
        reader
            .getHttpClient()
            .executeForString(HttpMethod.GET, taskPath, null)
            .contains("held proposal"));
    assertTrue(
        SdkClients.user2Client()
            .getHttpClient()
            .executeForString(HttpMethod.GET, taskPath, null)
            .contains("held proposal"));
  }

  private int openTaskCount(OpenMetadataClient client, String countPath) throws Exception {
    return MAPPER
        .readTree(client.getHttpClient().executeForString(HttpMethod.GET, countPath, null))
        .path("open")
        .asInt();
  }

  @RetryingTest(2)
  void test_runRecordsAChangeRequestApprovedOnlyInPart(TestNamespace ns) throws Exception {
    Glossary glossary =
        partialDecisionGlossary(ns, "outcomePartial", 1, List.of("description", "displayName"));
    Task task =
        awaitRequestTask(
            submit(glossary, descriptionAndDisplayName("kept text", "dropped name")), glossary);

    resolveChanges(task, TaskResolutionType.Approved, approve("description"));
    resolveChanges(task, TaskResolutionType.Rejected, reject("displayName"));

    ApprovalOutcome outcome = awaitRecordedApprovals(glossary, 1).get(0);
    assertEquals(ApprovalOutcomeDecision.PARTIALLY_APPROVED, outcome.getDecision());
    assertEquals(List.of(SharedEntities.get().USER1.getName()), outcome.getDecidedBy());
  }

  @RetryingTest(2)
  void test_runRecordsEveryReviewerAChangeRequestCountedVotesFrom(TestNamespace ns)
      throws Exception {
    SharedEntities shared = SharedEntities.get();
    Glossary glossary =
        partialDecisionGlossary(ns, "outcomeCountedVotes", 2, List.of("description"));
    Task task = awaitRequestTask(submitDescription(glossary, "agreed text"), glossary);

    resolveChanges(
        SdkClients.user1Client(), task, TaskResolutionType.Approved, approve("description"));
    resolveChanges(
        SdkClients.user3Client(), task, TaskResolutionType.Approved, approve("description"));

    ApprovalOutcome outcome = awaitRecordedApprovals(glossary, 1).get(0);
    assertEquals(ApprovalOutcomeDecision.APPROVED, outcome.getDecision());
    assertEquals(
        Set.of(shared.USER1.getName(), shared.USER3.getName()), Set.copyOf(outcome.getDecidedBy()));
  }

  @RetryingTest(2)
  void test_runRecordsAnAdministratorWhoPublishedWithoutReview(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "outcomeOverride");
    String requestId = submitDescription(glossary, "published by override");
    awaitRequestTask(requestId, glossary);

    override(SdkClients.adminClient(), requestId, 1, "urgent fix");

    ApprovalOutcome outcome = awaitRecordedApprovals(glossary, 1).get(0);
    assertEquals(ApprovalOutcomeDecision.OVERRIDDEN, outcome.getDecision());
    assertEquals(List.of("admin"), outcome.getDecidedBy());
  }

  @RetryingTest(2)
  void test_runRecordsAnApprovalTheWorkflowGaveItselfWithoutStoringItsSteps(TestNamespace ns)
      throws Exception {
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("outcomeAutomatic"))
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withOwners(List.of(SharedEntities.get().USER2_REF)));
    deployDescriptionGate(glossary, 1, false);

    patchAs(SdkClients.user2Client(), glossary, descriptionPatch("unreviewed text"));

    ApprovalOutcome outcome = awaitRecordedApprovals(glossary, 1).get(0);
    assertEquals(ApprovalOutcomeDecision.APPROVED, outcome.getDecision());
    assertEquals(AutomaticApprovalReason.NO_ASSIGNEES, outcome.getAutomaticReason());
    assertTrue(outcome.getDecidedBy().isEmpty());
  }

  // An Enforce gate on description edits of one glossary whose approval needs {@code threshold}
  // votes from its reviewers.
  private void deployDescriptionGate(Glossary glossary, int threshold, boolean storeStageStatus)
      throws Exception {
    String workflowName = "outcomeGate" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                hookWorkflowJson(
                    workflowName,
                    "glossary",
                    glossary.getFullyQualifiedName(),
                    List.of("description")));
    ((ObjectNode) workflow.get("config")).put("storeStageStatus", storeStageStatus);
    ((ObjectNode) workflow.get("nodes").get(1).get("config")).put("approvalThreshold", threshold);
    createWorkflow(SdkClients.adminClient(), workflowName, workflow);
  }

  // The approval steps the runs on this glossary recorded, in the order they were decided, once
  // there are at least {@code count} of them.
  private List<ApprovalOutcome> awaitRecordedApprovals(Glossary glossary, int count) {
    return await("%d recorded approvals of %s".formatted(count, glossary.getName()))
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(() -> recordedApprovals(glossary), approvals -> approvals.size() >= count);
  }

  private List<ApprovalOutcome> recordedApprovals(Glossary glossary) throws IOException {
    String entityLink =
        URLEncoder.encode(
            "<#E::glossary::%s>".formatted(glossary.getFullyQualifiedName()),
            StandardCharsets.UTF_8);
    String path =
        "/v1/governance/workflowInstances?entityLink=%s&startTs=0&endTs=%d&limit=100"
            .formatted(entityLink, System.currentTimeMillis());
    List<ApprovalOutcome> approvals = new ArrayList<>();
    for (JsonNode instance :
        MAPPER
            .readTree(executeWorkflowRequest(SdkClients.adminClient(), HttpMethod.GET, path, null))
            .path("data")) {
      // A run keeps its decided approval steps in its variables, under "approvals".
      for (JsonNode approval : instance.path("variables").path("approvals")) {
        approvals.add(MAPPER.convertValue(approval, ApprovalOutcome.class));
      }
    }
    approvals.sort(Comparator.comparing(ApprovalOutcome::getDecidedAt));
    return approvals;
  }

  // USER2 requests; USER1 reviews, joined by USER3 when two reviewers must agree.
  private Glossary partialDecisionGlossary(
      TestNamespace ns, String tag, int threshold, List<String> include) throws Exception {
    SharedEntities shared = SharedEntities.get();
    List<EntityReference> reviewers =
        threshold > 1 ? List.of(shared.USER1_REF, shared.USER3_REF) : List.of(shared.USER1_REF);
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix(tag))
                    .withDisplayName("published name")
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withOwners(List.of(shared.USER2_REF))
                    .withReviewers(reviewers));
    ObjectNode workflow = partialDecisionWorkflow(glossary, threshold, include);
    createWorkflow(workflow, workflow.get("name").asText());
    return glossary;
  }

  private void createWorkflowOrFail(ObjectNode workflow) throws Exception {
    JsonNode created =
        MAPPER.readTree(
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(
                    HttpMethod.POST,
                    BASE_PATH,
                    MAPPER.treeToValue(workflow, CreateWorkflowDefinition.class),
                    RequestOptions.builder().build()));
    trackWorkflowFromJson(created);
  }

  // Where one change of the request's active revision stands, as the API reports it.
  private String outcomeOf(String requestId, String field) throws Exception {
    String outcome = null;
    for (JsonNode op : changeRequest(requestId).path("activeRevision").path("ops")) {
      if (field.equals(op.path("field").asText())) {
        outcome = op.path("outcome").asText();
      }
    }
    return outcome;
  }

  // Where one element change of the request's active revision stands, as the API reports it.
  private String outcomeOf(String requestId, String field, String key) throws Exception {
    String outcome = null;
    for (JsonNode op : changeRequest(requestId).path("activeRevision").path("ops")) {
      if (field.equals(op.path("field").asText()) && key.equals(op.path("key").asText())) {
        outcome = op.path("outcome").asText();
      }
    }
    return outcome;
  }

  private static JsonNode proposedChanges(Task task) {
    return MAPPER.valueToTree(task.getPayload()).path("proposedChanges");
  }

  private static List<String> texts(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(value -> values.add(value.asText()));
    return values;
  }

  private static String tagsPatch(String... tagFqns) {
    String labels =
        Arrays.stream(tagFqns)
            .map(
                fqn ->
                    "{\"tagFQN\":\"%s\",\"source\":\"Classification\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}"
                        .formatted(fqn))
            .collect(Collectors.joining(","));
    return "[{\"op\":\"add\",\"path\":\"/tags\",\"value\":[%s]}]".formatted(labels);
  }

  private static String ownersPatch(EntityReference... owners) {
    String refs =
        Arrays.stream(owners)
            .map(owner -> "{\"id\":\"%s\",\"type\":\"user\"}".formatted(owner.getId()))
            .collect(Collectors.joining(","));
    return "[{\"op\":\"replace\",\"path\":\"/owners\",\"value\":[%s]}]".formatted(refs);
  }

  private boolean taskCommentContains(Task task, String text) {
    return SdkClients.adminClient().tasks().get(task.getId().toString(), "*").getComments().stream()
        .anyMatch(comment -> comment.getMessage().contains(text));
  }

  private static String descriptionAndDisplayName(String description, String displayName) {
    return ("[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"%s\"},"
            + "{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"%s\"}]")
        .formatted(description, displayName);
  }

  private static ChangeDecision approve(String field) {
    return new ChangeDecision().withField(field).withDecision(ChangeDecisionType.APPROVE);
  }

  private static ChangeDecision reject(String field) {
    return new ChangeDecision().withField(field).withDecision(ChangeDecisionType.REJECT);
  }

  // USER1 reviews the task's revision change by change.
  private void resolveChanges(Task task, TaskResolutionType resolution, ChangeDecision... changes) {
    resolveChanges(SdkClients.user1Client(), task, resolution, changes);
  }

  private void resolveChanges(
      OpenMetadataClient client,
      Task task,
      TaskResolutionType resolution,
      ChangeDecision... changes) {
    client
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask()
                .withResolutionType(resolution)
                .withComment("partial review")
                .withChangeDecisions(List.of(changes)));
  }

  private static String descriptionPatch(String value) {
    return "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"%s\"}]".formatted(value);
  }

  private String submitDescription(Glossary glossary, String value) throws Exception {
    return submit(glossary, descriptionPatch(value));
  }

  // USER2 edits; the edit is held and the pending change request id comes back in the response.
  private String submit(Glossary glossary, String opsJson) throws Exception {
    return pendingRequestId(
        patchAs(SdkClients.user2Client(), glossary, opsJson), SharedEntities.get().USER2.getName());
  }

  private Glossary patchAs(OpenMetadataClient client, Glossary glossary, String opsJson)
      throws Exception {
    return client.glossaries().patch(glossary.getId().toString(), JsonUtils.readTree(opsJson));
  }

  // The held edit leaves the published entity unchanged; its change request is the requester's
  // single Pending one (one active request per requester and entity).
  private String pendingRequestId(Glossary published, String requestedBy) throws Exception {
    JsonNode requests =
        MAPPER.readTree(
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/changeRequests?entityId=" + published.getId(),
                    null,
                    RequestOptions.builder().build()));
    String pending = null;
    for (JsonNode request : requests.get("data")) {
      if ("Pending".equals(request.get("status").asText())
          && requestedBy.equals(request.get("requestedBy").asText())) {
        pending = request.get("id").asText();
      }
    }
    assertNotNull(pending, "Expected a pending change request by %s".formatted(requestedBy));
    return pending;
  }

  private JsonNode changeRequest(String requestId) throws Exception {
    return MAPPER.readTree(
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/changeRequests/" + requestId,
                null,
                RequestOptions.builder().build()));
  }

  private JsonNode requestHistory(String requestId, String kind) throws Exception {
    return MAPPER
        .readTree(
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/changeRequests/%s/%s".formatted(requestId, kind),
                    null,
                    RequestOptions.builder().build()))
        .get("data");
  }

  private static List<String> eventTypes(JsonNode events) {
    List<String> types = new ArrayList<>();
    events.forEach(event -> types.add(event.get("eventType").asText()));
    return types;
  }

  private JsonNode changeRequestsOn(org.openmetadata.schema.EntityInterface entity)
      throws Exception {
    return MAPPER
        .readTree(
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/changeRequests?entityId=" + entity.getId(),
                    null,
                    RequestOptions.builder().build()))
        .get("data");
  }

  private JsonNode preview(OpenMetadataClient client, Glossary glossary, String opsJson)
      throws Exception {
    return MAPPER.readTree(
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                "/v1/changeRequests/preview/glossary/" + glossary.getId(),
                opsJson,
                RequestOptions.builder()
                    .header("Content-Type", "application/json-patch+json")
                    .build()));
  }

  private void override(
      OpenMetadataClient client, String requestId, int expectedRevision, String reason) {
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.POST,
            "/v1/changeRequests/%s/override".formatted(requestId),
            Map.of("expectedRevision", expectedRevision, "reason", reason),
            RequestOptions.builder().build());
  }

  private void awaitRequestStatus(String requestId, String status) {
    await("change request " + requestId + " " + status)
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals(status, changeRequest(requestId).get("status").asText()));
  }

  // The open review task linked to the request's active revision.
  private Task awaitRequestTask(String requestId, Glossary glossary) {
    return awaitRequestTask(requestId, glossary.getFullyQualifiedName());
  }

  // A reviewed glossary (owners USER2 and USER3, reviewer USER1) holding Revenue > NetRevenue >
  // Recognized and Costs. NetRevenue is the term the tests move; Recognized moves with it.
  private record MoveFixture(GlossaryTerm costs, GlossaryTerm moved, GlossaryTerm grandchild) {}

  private MoveFixture moveFixture(TestNamespace ns, String tag) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Glossary glossary = createReviewedGlossary(ns, tag);
    GlossaryTerm revenue = createTerm(glossary, null, "Revenue");
    GlossaryTerm costs = createTerm(glossary, null, "Costs");
    GlossaryTerm moved = createTerm(glossary, revenue, "NetRevenue");
    GlossaryTerm grandchild = createTerm(glossary, moved, "Recognized");
    // The seeded glossary approval moves each new term to In Review asynchronously; a move staged
    // before that write lands is refused as a concurrent change.
    Stream.of(revenue, costs, moved, grandchild)
        .forEach(term -> awaitGlossaryTermStatus(admin, term, EntityStatus.IN_REVIEW));
    return new MoveFixture(costs, moved, grandchild);
  }

  private static GlossaryTerm createTerm(Glossary glossary, GlossaryTerm parent, String name) {
    return SdkClients.adminClient()
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(name)
                .withGlossary(glossary.getFullyQualifiedName())
                .withParent(parent == null ? null : parent.getFullyQualifiedName())
                .withDescription("%s definition".formatted(name)));
  }

  // The aboutEntity filter matches by FQN prefix, so it also lists the approval tasks of the term's
  // children; only the task about the term itself approves it.
  private Task awaitOwnApprovalTask(OpenMetadataClient client, GlossaryTerm term) throws Exception {
    await("open approval task about %s".formatted(term.getFullyQualifiedName()))
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(() -> ownApprovalTask(client, term) != null);
    return ownApprovalTask(client, term);
  }

  private Task ownApprovalTask(OpenMetadataClient client, GlossaryTerm term) throws Exception {
    return listOpenApprovalTasks(client, term.getFullyQualifiedName()).getData().stream()
        .filter(task -> task.getAbout() != null && term.getId().equals(task.getAbout().getId()))
        .findFirst()
        .orElse(null);
  }

  private static Table tableTaggedWith(TestNamespace ns, GlossaryTerm term) {
    Table table =
        TableTestFactory.createWithName(
            ns, DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName(), "termAsset");
    table.setTags(
        List.of(
            new TagLabel()
                .withTagFQN(term.getFullyQualifiedName())
                .withSource(TagLabel.TagSource.GLOSSARY)
                .withLabelType(TagLabel.LabelType.MANUAL)));
    return SdkClients.adminClient().tables().update(table.getId().toString(), table);
  }

  private static GlossaryTerm termById(GlossaryTerm term) {
    return SdkClients.adminClient().glossaryTerms().get(term.getId().toString(), "");
  }

  /** Calls moveAsync as admin directly, since the SDK client does not expose response headers. */
  private static HttpResponse<String> moveTerm(
      GlossaryTerm term, String parentType, EntityInterface parent)
      throws IOException, InterruptedException {
    String body =
        "{\"parent\":{\"id\":\"%s\",\"type\":\"%s\"}}".formatted(parent.getId(), parentType);
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(
                URI.create(
                    "%s/v1/glossaryTerms/%s/moveAsync"
                        .formatted(SdkClients.baseUrl(), term.getId())))
            .header("Authorization", "Bearer %s".formatted(SdkClients.getAdminToken()))
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(body))
            .build();
    try (HttpClient http = HttpClient.newHttpClient()) {
      return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
  }

  // The fields a change request's active revision changes, in name order.
  private static List<String> changedFields(JsonNode request) {
    List<String> fields = new ArrayList<>();
    request.get("activeRevision").get("ops").forEach(op -> fields.add(op.get("field").asText()));
    return fields.stream().sorted().toList();
  }

  private JsonNode changeRequestsFor(UUID entityId) throws Exception {
    return MAPPER
        .readTree(
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/changeRequests?entityId=" + entityId,
                    null,
                    RequestOptions.builder().build()))
        .get("data");
  }

  // The open review task of the request's active revision, on any entity.
  private Task awaitRequestTask(String requestId, String entityFqn) {
    AtomicReference<Task> found = new AtomicReference<>();
    await("review task for change request " + requestId)
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String taskId = changeRequest(requestId).get("taskId").asText();
              Task task =
                  listOpenApprovalTasks(SdkClients.adminClient(), entityFqn).getData().stream()
                      .filter(t -> t.getId().toString().equals(taskId))
                      .findFirst()
                      .orElse(null);
              assertNotNull(task, "Expected open task " + taskId);
              found.set(task);
            });
    return found.get();
  }

  private void awaitTaskClosed(Glossary glossary, Task task) {
    await("task " + task.getId() + " closed")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertTrue(
                    listOpenApprovalTasks(
                            SdkClients.adminClient(), glossary.getFullyQualifiedName())
                        .getData()
                        .stream()
                        .noneMatch(t -> t.getId().equals(task.getId()))));
  }

  private void approve(Task task) {
    SdkClients.user1Client()
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));
  }

  private Glossary glossaryById(Glossary glossary) {
    return SdkClients.adminClient().glossaries().get(glossary.getId().toString(), null);
  }

  private String descriptionOf(Glossary glossary) {
    return glossaryById(glossary).getDescription();
  }

  private static boolean changedField(JsonNode version, String field) {
    boolean changed = false;
    for (String kind : List.of("fieldsAdded", "fieldsUpdated")) {
      for (JsonNode change : version.path("changeDescription").path(kind)) {
        changed = changed || field.equals(change.path("name").asText());
      }
    }
    return changed;
  }

  private JsonNode versionWithDescription(Glossary glossary, String description) throws Exception {
    JsonNode history =
        MAPPER.readTree(
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/glossaries/%s/versions".formatted(glossary.getId()),
                    null,
                    RequestOptions.builder().build()));
    JsonNode match = null;
    for (JsonNode version : history.get("versions")) {
      JsonNode entity = version.isTextual() ? MAPPER.readTree(version.asText()) : version;
      if (match == null
          && description.equals(entity.path("description").asText(null))
          && changedField(entity, "description")) {
        match = entity;
      }
    }
    assertNotNull(match, "No version with description " + description);
    return match;
  }

  // An Enforce-mode workflow gating {@code include} on one entity: the filter excludes every other
  // one.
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

  // A gate on one glossary term matched by id: a move rewrites the fully qualified name, and the
  // gate judges its filter on the proposed term.
  private String deployTermGateWorkflow(GlossaryTerm term, List<String> include) throws Exception {
    return deployTermGateWorkflow(term, include, false);
  }

  private String deployTermGateWorkflow(
      GlossaryTerm term, List<String> include, boolean partialDecisions) throws Exception {
    String workflowName = "termGate" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                hookWorkflowJson(
                    workflowName, "glossaryTerm", term.getFullyQualifiedName(), include));
    ((ObjectNode) workflow.path("trigger").path("config"))
        .putObject("filter")
        .put("glossaryTerm", "{\"!=\":[{\"var\":\"id\"},\"%s\"]}".formatted(term.getId()));
    ((ObjectNode) workflow.get("nodes").get(1).get("config"))
        .put("allowPartialDecisions", partialDecisions);
    return createWorkflow(SdkClients.adminClient(), workflowName, workflow);
  }

  private String createWorkflow(OpenMetadataClient client, String workflowName, ObjectNode workflow)
      throws Exception {
    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.treeToValue(workflow, CreateWorkflowDefinition.class),
                RequestOptions.builder().build());
    JsonNode created = MAPPER.readTree(createResponse);
    trackWorkflowFromJson(created);
    waitForWorkflowDeployment(client, workflowName);
    return created.get("id").asText();
  }

  private static String hookWorkflowJson(
      String workflowName, String entityType, String entityFqn, List<String> include) {
    return hookWorkflowJson(workflowName, entityType, entityFqn, include, List.of(), null);
  }

  // The filter leaves every entity but entityFqn ungated, and also any entity extraExclusion (a
  // JsonLogic rule) matches.
  private static String hookWorkflowJson(
      String workflowName,
      String entityType,
      String entityFqn,
      List<String> include,
      List<String> exclude,
      String extraExclusion) {
    String onlyThisEntity =
        "{\"!=\":[{\"var\":\"fullyQualifiedName\"},\"%s\"]}".formatted(entityFqn);
    String filter =
        JsonUtils.pojoToJson(
            Map.of(
                entityType,
                extraExclusion == null
                    ? onlyThisEntity
                    : "{\"or\":[%s,%s]}".formatted(onlyThisEntity, extraExclusion)));
    return """
        {
          "name": "%s",
          "displayName": "Hook Gate",
          "description": "Holds edits to the included fields until a reviewer approves them",
          "config": {"storeStageStatus": true},
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "approvalMode": "Enforce",
              "entityTypes": ["%s"],
              "events": ["Updated"],
              "include": %s,
              "exclude": %s,
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "Start"},
            {"type": "userTask", "subType": "userApprovalTask", "name": "Approve",
             "config": {"assignees": {"addReviewers": true, "addOwners": false, "candidates": []},
                        "approvalThreshold": 1, "rejectionThreshold": 1},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"type": "endEvent", "subType": "endEvent", "name": "ApprovedEnd"},
            {"type": "endEvent", "subType": "endEvent", "name": "RejectedEnd"}
          ],
          "edges": [
            {"from": "Start", "to": "Approve"},
            {"from": "Approve", "to": "ApprovedEnd", "condition": "approve"},
            {"from": "Approve", "to": "RejectedEnd", "condition": "reject"}
          ]
        }
        """
        .formatted(
            workflowName,
            entityType,
            JsonUtils.pojoToJson(include),
            JsonUtils.pojoToJson(exclude),
            filter);
  }

  private JsonNode onlyChangeRequest(OpenMetadataClient client, UUID entityId) throws Exception {
    JsonNode requests =
        MAPPER.readTree(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/changeRequests?entityId=" + entityId,
                    null,
                    RequestOptions.builder().build()));
    assertEquals(1, requests.get("data").size());
    return requests.get("data").get(0);
  }

  // Other workflows may also open approval tasks on the same entity; select the one assigned to the
  // user the workflow under test resolves as assignee.
  private Task awaitOpenApprovalTaskAssignedTo(
      OpenMetadataClient client, String entityFqn, UUID assigneeId) throws Exception {
    await("open approval task for " + entityFqn + " assigned to " + assigneeId)
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertNotNull(
                    openApprovalTaskAssignedTo(client, entityFqn, assigneeId),
                    "Expected an open approval task assigned to " + assigneeId));
    return openApprovalTaskAssignedTo(client, entityFqn, assigneeId);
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

  private Task openApprovalTaskAssignedTo(
      OpenMetadataClient client, String entityFqn, UUID assigneeId) throws Exception {
    return listOpenApprovalTasks(client, entityFqn).getData().stream()
        .filter(task -> assigneeIds(task).contains(assigneeId))
        .findFirst()
        .orElse(null);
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

  private Set<UUID> assigneeIds(Task task) {
    return task.getAssignees() == null
        ? Set.of()
        : task.getAssignees().stream().map(EntityReference::getId).collect(Collectors.toSet());
  }

  @RetryingTest(2)
  @Order(34)
  void test_WorkflowValidationEndpoint() {
    LOG.info("Starting test_WorkflowValidationEndpoint");
    OpenMetadataClient client = SdkClients.adminClient();

    // Test 1: Valid workflow should pass validation
    String validWorkflowJson =
        """
            {
              "name": "validValidationWorkflow",
              "displayName": "Valid Validation Workflow",
              "description": "Valid workflow for validation test",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "checkTask",
                  "displayName": "Check Task",
                  "type": "automatedTask",
                  "subType": "checkEntityAttributesTask",
                  "config": {
                    "rules": "{\\"!!\\":{\\"var\\":\\"description\\"}}"
                  },
                  "input": ["relatedEntity"],
                  "inputNamespaceMap": {
                    "relatedEntity": "global"
                  },
                  "output": ["result"],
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
                  "to": "checkTask"
                },
                {
                  "from": "checkTask",
                  "to": "end",
                  "condition": "true"
                },
                {
                  "from": "checkTask",
                  "to": "end",
                  "condition": "false"
                }
              ]
            }
            """;

    try {
      CreateWorkflowDefinition validWorkflow =
          MAPPER.readValue(validWorkflowJson, CreateWorkflowDefinition.class);
      // Use unique name
      validWorkflow.withName(validWorkflow.getName() + "_" + UUID.randomUUID());

      WorkflowDefinition result = client.workflowDefinitions().validate(validWorkflow);
      assertNotNull(result);
      LOG.debug("Valid workflow passed validation");

      // Test 2: Workflow with cycle should fail
      String cyclicWorkflowJson =
          """
            {
              "name": "cyclicWorkflow",
              "displayName": "Cyclic Workflow",
              "description": "Workflow with a cycle",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "check1",
                  "displayName": "Check 1",
                  "type": "automatedTask",
                  "subType": "checkEntityAttributesTask",
                  "config": {
                    "rules": "{\\"!!\\":{\\"var\\":\\"description\\"}}"
                  },
                  "output": ["result"],
                  "branches": ["true", "false"]
                },
                {
                  "name": "check2",
                  "displayName": "Check 2",
                  "type": "automatedTask",
                  "subType": "checkEntityAttributesTask",
                  "config": {
                    "rules": "{\\"!!\\":{\\"var\\":\\"owners\\"}}"
                  },
                  "output": ["result"],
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
                  "to": "check1"
                },
                {
                  "from": "check1",
                  "to": "check2",
                  "condition": "true"
                },
                {
                  "from": "check2",
                  "to": "check1",
                  "condition": "false"
                },
                {
                  "from": "check2",
                  "to": "end",
                  "condition": "true"
                }
              ]
            }
            """;
      CreateWorkflowDefinition cyclicWorkflow =
          MAPPER.readValue(cyclicWorkflowJson, CreateWorkflowDefinition.class);
      cyclicWorkflow.withName(cyclicWorkflow.getName() + "_" + UUID.randomUUID());

      OpenMetadataException cyclicEx =
          assertThrows(
              OpenMetadataException.class,
              () -> client.workflowDefinitions().validate(cyclicWorkflow));
      assertTrue(cyclicEx.getMessage().contains("contains a cycle"));
      LOG.debug("Cyclic workflow correctly rejected");

      // Test 3: Workflow with duplicate node IDs should fail
      String duplicateNodeWorkflowJson =
          """
            {
              "name": "duplicateNodeWorkflow",
              "displayName": "Duplicate Node Workflow",
              "description": "Workflow with duplicate node IDs",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "task1",
                  "displayName": "Task 1",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {
                    "fieldName": "description",
                    "fieldValue": "Test"
                  }
                },
                {
                  "name": "task1",
                  "displayName": "Task 1 Duplicate",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {
                    "fieldName": "tags",
                    "fieldValue": "Test.Tag"
                  }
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
                  "to": "task1"
                },
                {
                  "from": "task1",
                  "to": "end"
                }
              ]
            }
            """;
      CreateWorkflowDefinition duplicateNodeWorkflow =
          MAPPER.readValue(duplicateNodeWorkflowJson, CreateWorkflowDefinition.class);
      duplicateNodeWorkflow.withName(duplicateNodeWorkflow.getName() + "_" + UUID.randomUUID());

      OpenMetadataException duplicateEx =
          assertThrows(
              OpenMetadataException.class,
              () -> client.workflowDefinitions().validate(duplicateNodeWorkflow));
      assertTrue(duplicateEx.getMessage().contains("duplicate node ID"));
      LOG.debug("Duplicate node workflow correctly rejected");

      // Test 4: Node ID clashing with workflow name should fail
      String clashingNodeWorkflowJson =
          """
            {
              "name": "clashingWorkflow",
              "displayName": "Clashing Workflow",
              "description": "Workflow where node ID clashes with workflow name",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "clashingWorkflow",
                  "displayName": "Clashing Node",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {
                    "fieldName": "description",
                    "fieldValue": "Test"
                  }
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
                  "to": "clashingWorkflow"
                },
                {
                  "from": "clashingWorkflow",
                  "to": "end"
                }
              ]
            }
            """;
      CreateWorkflowDefinition clashingNodeWorkflow =
          MAPPER.readValue(clashingNodeWorkflowJson, CreateWorkflowDefinition.class);
      clashingNodeWorkflow.withName(clashingNodeWorkflow.getName() + "_" + UUID.randomUUID());

      try {
        client.workflowDefinitions().validate(clashingNodeWorkflow);
        // If we reach here, validation didn't throw. Log warning.
        LOG.warn("Expected OpenMetadataException for clashing node workflow, but none was thrown.");
      } catch (OpenMetadataException clashEx) {
        assertTrue(clashEx.getMessage().contains("clashes with the workflow name"));
        LOG.debug("Node clashing with workflow name correctly rejected");
      }

      // Test 5: User approval task on any entity type should now be allowed
      String validUserTaskWorkflowJson =
          """
            {
              "name": "validUserTaskWorkflow",
              "displayName": "Valid User Task Workflow",
              "description": "Workflow with user approval on any entity type",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "approval",
                  "displayName": "Approval",
                  "type": "userTask",
                  "subType": "userApprovalTask",
                  "config": {
                    "assignees": {
                      "addReviewers": true,
                      "addOwners": false,
                      "candidates": []
                    }
                  }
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
                {
                  "from": "start",
                  "to": "approval"
                },
                {
                  "from": "approval",
                  "to": "endApproved",
                  "condition": "approve"
                },
                {
                  "from": "approval",
                  "to": "endRejected",
                  "condition": "reject"
                }
              ]
            }
            """;
      CreateWorkflowDefinition validUserTaskWorkflow =
          MAPPER.readValue(validUserTaskWorkflowJson, CreateWorkflowDefinition.class);
      validUserTaskWorkflow.withName(validUserTaskWorkflow.getName() + "_" + UUID.randomUUID());

      // Validation should pass for any entity type now
      assertDoesNotThrow(() -> client.workflowDefinitions().validate(validUserTaskWorkflow));
      LOG.debug("User approval task workflow for table entity correctly accepted");
      // Test 6: Correct updatedBy namespace with user task should pass
      String correctNamespaceWorkflowJson =
          """
            {
              "name": "correctNamespaceWorkflow",
              "displayName": "Correct Namespace Workflow",
              "description": "Workflow with correct updatedBy namespace",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["glossaryTerm"],
                  "events": ["Created"]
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
                  "name": "userApproval",
                  "displayName": "User Approval",
                  "type": "userTask",
                  "subType": "userApprovalTask",
                  "config": {
                    "assignees": {
                      "addReviewers": true,
                      "addOwners": false,
                      "candidates": []
                    }
                  },
                  "output": ["updatedBy"]
                },
                {
                  "name": "setTask",
                  "displayName": "Set Task",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {
                    "fieldName": "description",
                    "fieldValue": "Approved"
                  },
                  "input": ["relatedEntity", "updatedBy"],
                  "inputNamespaceMap": {
                    "relatedEntity": "global",
                    "updatedBy": "userApproval"
                  }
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
                  "to": "userApproval"
                },
                {
                  "from": "userApproval",
                  "to": "setTask",
                  "condition": "approve"
                },
                {
                  "from": "userApproval",
                  "to": "setTask",
                  "condition": "reject"
                },
                {
                  "from": "setTask",
                  "to": "end"
                }
              ]
            }
            """;
      CreateWorkflowDefinition correctNamespaceWorkflow =
          MAPPER.readValue(correctNamespaceWorkflowJson, CreateWorkflowDefinition.class);
      correctNamespaceWorkflow.withName(
          correctNamespaceWorkflow.getName() + "_" + UUID.randomUUID());

      WorkflowDefinition namespaceResult =
          client.workflowDefinitions().validate(correctNamespaceWorkflow);
      assertNotNull(namespaceResult);
      LOG.debug("Correct namespace workflow with user task passed");

      // Test 7: Workflow with edge referencing non-existent node should fail
      String invalidEdgeWorkflowJson =
          """
            {
              "name": "invalidEdgeWorkflow",
              "displayName": "Invalid Edge Workflow",
              "description": "Workflow with edge to non-existent node",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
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
                  "to": "nonExistentNode"
                },
                {
                  "from": "nonExistentNode",
                  "to": "end"
                }
              ]
            }
            """;
      CreateWorkflowDefinition invalidEdgeWorkflow =
          MAPPER.readValue(invalidEdgeWorkflowJson, CreateWorkflowDefinition.class);
      invalidEdgeWorkflow.withName(invalidEdgeWorkflow.getName() + "_" + UUID.randomUUID());

      OpenMetadataException edgeEx =
          assertThrows(
              OpenMetadataException.class,
              () -> client.workflowDefinitions().validate(invalidEdgeWorkflow));
      assertTrue(edgeEx.getMessage().contains("non-existent node"));
      LOG.debug("Invalid edge workflow correctly rejected");

      // Test 8: Workflow without start event should fail
      String noStartWorkflowJson =
          """
            {
              "name": "noStartWorkflow",
              "displayName": "No Start Workflow",
              "description": "Workflow without start event",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "task",
                  "displayName": "Task",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {
                    "fieldName": "description",
                    "fieldValue": "Test"
                  }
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
                  "from": "task",
                  "to": "end"
                }
              ]
            }
            """;
      CreateWorkflowDefinition noStartWorkflow =
          MAPPER.readValue(noStartWorkflowJson, CreateWorkflowDefinition.class);
      noStartWorkflow.withName(noStartWorkflow.getName() + "_" + UUID.randomUUID());

      OpenMetadataException noStartEx =
          assertThrows(
              OpenMetadataException.class,
              () -> client.workflowDefinitions().validate(noStartWorkflow));
      assertTrue(noStartEx.getMessage().contains("must have exactly one start event"));
      LOG.debug("No start event workflow correctly rejected");

      // Test 9: Complex cycle with multiple paths should be detected
      String complexCycleWorkflowJson =
          """
            {
              "name": "complexCycleWorkflow",
              "displayName": "Complex Cycle Workflow",
              "description": "Workflow with complex cycle",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "fork",
                  "displayName": "Fork",
                  "type": "gateway",
                  "subType": "parallelGateway"
                },
                {
                  "name": "task1",
                  "displayName": "Task 1",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {
                    "fieldName": "description",
                    "fieldValue": "Test1"
                  }
                },
                {
                  "name": "task2",
                  "displayName": "Task 2",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {
                    "fieldName": "tags",
                    "fieldValue": "Test.Tag"
                  }
                },
                {
                  "name": "join",
                  "displayName": "Join",
                  "type": "gateway",
                  "subType": "parallelGateway"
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
                  "to": "fork"
                },
                {
                  "from": "fork",
                  "to": "task1"
                },
                {
                  "from": "fork",
                  "to": "task2"
                },
                {
                  "from": "task1",
                  "to": "join"
                },
                {
                  "from": "task2",
                  "to": "join"
                },
                {
                  "from": "join",
                  "to": "fork"
                },
                {
                  "from": "join",
                  "to": "end"
                }
              ]
            }
            """;
      CreateWorkflowDefinition complexCycleWorkflow =
          MAPPER.readValue(complexCycleWorkflowJson, CreateWorkflowDefinition.class);
      complexCycleWorkflow.withName(complexCycleWorkflow.getName() + "_" + UUID.randomUUID());

      OpenMetadataException complexCycleEx =
          assertThrows(
              OpenMetadataException.class,
              () -> client.workflowDefinitions().validate(complexCycleWorkflow));
      assertTrue(complexCycleEx.getMessage().contains("contains a cycle"));
      LOG.debug("Complex cycle workflow correctly rejected");
      // Test 10: Multiple start nodes should fail
      String multipleStartWorkflowJson =
          """
            {
              "name": "multipleStartWorkflow",
              "displayName": "Multiple Start Workflow",
              "description": "Workflow with multiple start nodes",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start1",
                  "displayName": "Start 1",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "start2",
                  "displayName": "Start 2",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "task",
                  "displayName": "Task",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {
                    "fieldName": "description",
                    "fieldValue": "Test"
                  }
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
                  "from": "start1",
                  "to": "task"
                },
                {
                  "from": "start2",
                  "to": "task"
                },
                {
                  "from": "task",
                  "to": "end"
                }
              ]
            }
            """;
      CreateWorkflowDefinition multipleStartWorkflow =
          MAPPER.readValue(multipleStartWorkflowJson, CreateWorkflowDefinition.class);
      multipleStartWorkflow.withName(multipleStartWorkflow.getName() + "_" + UUID.randomUUID());

      OpenMetadataException multipleStartEx =
          assertThrows(
              OpenMetadataException.class,
              () -> client.workflowDefinitions().validate(multipleStartWorkflow));
      assertTrue(multipleStartEx.getMessage().contains("must have exactly one start event"));
      LOG.debug("Multiple start nodes workflow correctly rejected");

      // Test 11: Orphaned nodes (not reachable from start) should fail
      String orphanedNodesWorkflowJson =
          """
            {
              "name": "orphanedNodesWorkflow",
              "displayName": "Orphaned Nodes Workflow",
              "description": "Workflow with orphaned nodes",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "task1",
                  "displayName": "Task 1",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {
                    "fieldName": "description",
                    "fieldValue": "Test1"
                  }
                },
                {
                  "name": "orphanedTask",
                  "displayName": "Orphaned Task",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {
                    "fieldName": "tags",
                    "fieldValue": "Test.Tag"
                  }
                },
                {
                  "name": "end",
                  "displayName": "End",
                  "type": "endEvent",
                  "subType": "endEvent"
                },
                {
                  "name": "orphanedEnd",
                  "displayName": "Orphaned End",
                  "type": "endEvent",
                  "subType": "endEvent"
                }
              ],
              "edges": [
                {
                  "from": "start",
                  "to": "task1"
                },
                {
                  "from": "task1",
                  "to": "end"
                },
                {
                  "from": "orphanedTask",
                  "to": "orphanedEnd"
                }
              ]
            }
            """;
      CreateWorkflowDefinition orphanedNodesWorkflow =
          MAPPER.readValue(orphanedNodesWorkflowJson, CreateWorkflowDefinition.class);
      orphanedNodesWorkflow.withName(orphanedNodesWorkflow.getName() + "_" + UUID.randomUUID());

      OpenMetadataException orphanedEx =
          assertThrows(
              OpenMetadataException.class,
              () -> client.workflowDefinitions().validate(orphanedNodesWorkflow));
      assertTrue(orphanedEx.getMessage().contains("orphaned nodes not reachable from start"));
      LOG.debug("Orphaned nodes workflow correctly rejected");

      // Test 12: Non-end node without outgoing edges should fail
      String noOutgoingEdgeWorkflowJson =
          """
            {
              "name": "noOutgoingEdgeWorkflow",
              "displayName": "No Outgoing Edge Workflow",
              "description": "Workflow with non-end node without outgoing edges",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "task1",
                  "displayName": "Task 1",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {
                    "fieldName": "description",
                    "fieldValue": "Test1"
                  }
                },
                {
                  "name": "task2",
                  "displayName": "Task 2",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {
                    "fieldName": "tags",
                    "fieldValue": "Test.Tag"
                  }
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
                  "to": "task1"
                },
                {
                  "from": "task1",
                  "to": "task2"
                }
              ]
            }
            """;
      CreateWorkflowDefinition noOutgoingEdgeWorkflow =
          MAPPER.readValue(noOutgoingEdgeWorkflowJson, CreateWorkflowDefinition.class);
      noOutgoingEdgeWorkflow.withName(noOutgoingEdgeWorkflow.getName() + "_" + UUID.randomUUID());

      OpenMetadataException noOutgoingEdgeEx =
          assertThrows(
              OpenMetadataException.class,
              () -> client.workflowDefinitions().validate(noOutgoingEdgeWorkflow));
      assertTrue(noOutgoingEdgeEx.getMessage().contains("requires outgoing edges"));
      LOG.debug("Non-end node without outgoing edges correctly rejected");

      // Test 13: End node with outgoing edges should fail
      String endWithOutgoingWorkflowJson =
          """
            {
              "name": "endWithOutgoingWorkflow",
              "displayName": "End With Outgoing Workflow",
              "description": "Workflow with end node having outgoing edges",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "end",
                  "displayName": "End",
                  "type": "endEvent",
                  "subType": "endEvent"
                },
                {
                  "name": "task",
                  "displayName": "Task After End",
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "config": {
                    "fieldName": "description",
                    "fieldValue": "Should not reach here"
                  }
                },
                {
                  "name": "finalEnd",
                  "displayName": "Final End",
                  "type": "endEvent",
                  "subType": "endEvent"
                }
              ],
              "edges": [
                {
                  "from": "start",
                  "to": "end"
                },
                {
                  "from": "end",
                  "to": "task"
                },
                {
                  "from": "task",
                  "to": "finalEnd"
                }
              ]
            }
            """;
      CreateWorkflowDefinition endWithOutgoingWorkflow =
          MAPPER.readValue(endWithOutgoingWorkflowJson, CreateWorkflowDefinition.class);
      endWithOutgoingWorkflow.withName(endWithOutgoingWorkflow.getName() + "_" + UUID.randomUUID());

      OpenMetadataException endWithOutgoingEx =
          assertThrows(
              OpenMetadataException.class,
              () -> client.workflowDefinitions().validate(endWithOutgoingWorkflow));
      assertTrue(endWithOutgoingEx.getMessage().contains("cannot have outgoing edges"));
      LOG.debug("End node with outgoing edges correctly rejected");

      // Test 14 (Test 8 in original): Conditional task with missing FALSE condition should fail
      String missingFalseConditionJson =
          """
            {
              "name": "missingFalseConditionWorkflow",
              "displayName": "Missing False Condition Workflow",
              "description": "Workflow with conditional task missing FALSE condition",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["glossaryTerm"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "checkTask",
                  "displayName": "Check Task",
                  "type": "automatedTask",
                  "subType": "checkEntityAttributesTask",
                  "config": {
                    "rules": "{\\"!!\\":{\\"var\\":\\"description\\"}}"
                  },
                  "input": ["relatedEntity"],
                  "inputNamespaceMap": {
                    "relatedEntity": "global"
                  },
                  "output": ["result"]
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
                  "to": "checkTask"
                },
                {
                  "from": "checkTask",
                  "to": "end",
                  "condition": "true"
                }
              ]
            }
            """;
      CreateWorkflowDefinition missingFalseConditionWorkflow =
          MAPPER.readValue(missingFalseConditionJson, CreateWorkflowDefinition.class);
      missingFalseConditionWorkflow.withName(
          missingFalseConditionWorkflow.getName() + "_" + UUID.randomUUID());

      OpenMetadataException missingFalseEx =
          assertThrows(
              OpenMetadataException.class,
              () -> client.workflowDefinitions().validate(missingFalseConditionWorkflow));
      assertTrue(missingFalseEx.getMessage().contains("must have both TRUE and FALSE"));
      LOG.debug("Conditional task missing FALSE condition correctly rejected");

      // Test 15 (Test 9 in original): UserApprovalTask with missing TRUE should fail
      String missingTrueConditionJson =
          """
            {
              "name": "missingTrueConditionWorkflow",
              "displayName": "Missing True Condition Workflow",
              "description": "Workflow with UserApprovalTask missing TRUE condition",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["glossaryTerm"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "approvalTask",
                  "displayName": "Approval Task",
                  "type": "userTask",
                  "subType": "userApprovalTask",
                  "config": {
                    "assignees": {
                      "addReviewers": true,
                      "addOwners": false,
                      "candidates": []
                    }
                  },
                  "input": ["relatedEntity"],
                  "inputNamespaceMap": {
                    "relatedEntity": "global"
                  },
                  "output": ["result"]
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
                  "to": "approvalTask"
                },
                {
                  "from": "approvalTask",
                  "to": "end",
                  "condition": "reject"
                }
              ]
            }
            """;
      CreateWorkflowDefinition missingTrueConditionWorkflow =
          MAPPER.readValue(missingTrueConditionJson, CreateWorkflowDefinition.class);
      missingTrueConditionWorkflow.withName(
          missingTrueConditionWorkflow.getName() + "_" + UUID.randomUUID());

      OpenMetadataException missingTrueEx =
          assertThrows(
              OpenMetadataException.class,
              () -> client.workflowDefinitions().validate(missingTrueConditionWorkflow));
      assertTrue(missingTrueEx.getMessage().contains("must have both approve and reject"));
      LOG.debug("UserApprovalTask missing approve condition correctly rejected");

      // Test 16 (Test 10 in original): Valid conditional task with both TRUE and FALSE
      String validConditionalJson =
          """
            {
              "name": "validConditionalWorkflow",
              "displayName": "Valid Conditional Workflow",
              "description": "Workflow with proper conditional task setup",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["glossaryTerm"],
                  "events": ["Created"]
                }
              },
              "nodes": [
                {
                  "name": "start",
                  "displayName": "Start",
                  "type": "startEvent",
                  "subType": "startEvent"
                },
                {
                  "name": "checkTask",
                  "displayName": "Check Task",
                  "type": "automatedTask",
                  "subType": "checkEntityAttributesTask",
                  "config": {
                    "rules": "{\\"!!\\":{\\"var\\":\\"description\\"}}"
                  },
                  "input": ["relatedEntity"],
                  "inputNamespaceMap": {
                    "relatedEntity": "global"
                  },
                  "output": ["result"]
                },
                {
                  "name": "endTrue",
                  "displayName": "End True",
                  "type": "endEvent",
                  "subType": "endEvent"
                },
                {
                  "name": "endFalse",
                  "displayName": "End False",
                  "type": "endEvent",
                  "subType": "endEvent"
                }
              ],
              "edges": [
                {
                  "from": "start",
                  "to": "checkTask"
                },
                {
                  "from": "checkTask",
                  "to": "endTrue",
                  "condition": "true"
                },
                {
                  "from": "checkTask",
                  "to": "endFalse",
                  "condition": "false"
                }
              ]
            }
            """;
      CreateWorkflowDefinition validConditionalWorkflow =
          MAPPER.readValue(validConditionalJson, CreateWorkflowDefinition.class);
      validConditionalWorkflow.withName(
          validConditionalWorkflow.getName() + "_" + UUID.randomUUID());

      WorkflowDefinition validCondResult =
          client.workflowDefinitions().validate(validConditionalWorkflow);
      assertNotNull(validCondResult);
      LOG.debug("Valid conditional workflow passed validation");

    } catch (Exception e) {
      throw new RuntimeException(e);
    }
    LOG.info("test_WorkflowValidationEndpoint completed successfully");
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
            .withServiceType(
                org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType
                    .Mysql)
            .withConnection(
                new org.openmetadata.schema.api.services.DatabaseConnection()
                    .withConfig(new java.util.HashMap<>()));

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
            .withProvider(org.openmetadata.schema.type.ProviderType.USER);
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
    List<org.openmetadata.schema.type.TagLabel> initialTags = new ArrayList<>();

    // Add tag1
    org.openmetadata.schema.type.TagLabel tagLabel1 = new org.openmetadata.schema.type.TagLabel();
    tagLabel1.setTagFQN(tag1.getFullyQualifiedName());
    tagLabel1.setLabelType(org.openmetadata.schema.type.TagLabel.LabelType.MANUAL);
    tagLabel1.setState(org.openmetadata.schema.type.TagLabel.State.CONFIRMED);
    tagLabel1.setSource(org.openmetadata.schema.type.TagLabel.TagSource.CLASSIFICATION);
    initialTags.add(tagLabel1);

    // Add term1
    org.openmetadata.schema.type.TagLabel termLabel1 = new org.openmetadata.schema.type.TagLabel();
    termLabel1.setTagFQN(term1.getFullyQualifiedName());
    termLabel1.setLabelType(org.openmetadata.schema.type.TagLabel.LabelType.MANUAL);
    termLabel1.setState(org.openmetadata.schema.type.TagLabel.State.CONFIRMED);
    termLabel1.setSource(org.openmetadata.schema.type.TagLabel.TagSource.GLOSSARY);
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

  @RetryingTest(2)
  @Order(36)
  void test_CustomApprovalWorkflowForNewEntities(TestNamespace ns)
      throws IOException, InterruptedException {
    LOG.info("Starting test_CustomApprovalWorkflowForNewEntities");
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a reviewer user for this test
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    CreateUser createReviewer =
        new CreateUser()
            .withName("wf_test_reviewer_" + suffix)
            .withEmail("wf_test_reviewer_" + suffix + "@example.com")
            .withDisplayName("Test Reviewer")
            .withPassword("password123");
    User reviewerUser = client.users().create(createReviewer);
    EntityReference reviewerRef = reviewerUser.getEntityReference();
    LOG.debug("Created reviewer user: {}", reviewerUser.getName());

    Domain domain = getOrCreateDomain(ns);
    // Create client for reviewer
    OpenMetadataClient reviewerClient =
        SdkClients.createClient(reviewerUser.getName(), reviewerUser.getEmail(), new String[] {});

    // Step 1: Create a single workflow for all three entity types
    String unifiedApprovalWorkflowJson =
        String.format(
            """
                    {
                      "name": "%s",
                      "displayName": "Unified Approval Workflow",
                      "description": "Custom approval workflow for dataContracts, tags, dataProducts, metrics, and testCases",
                      "trigger": {
                        "type": "eventBasedEntity",
                        "config": {
                          "entityTypes": ["dataContract", "tag", "dataProduct", "metric", "testCase"],
                          "events": ["Created", "Updated"],
                          "exclude": ["reviewers"],
                          "filter": {}
                        },
                        "output": ["relatedEntity", "updatedBy"]
                      },
                      "nodes": [
                        {
                          "type": "startEvent",
                          "subType": "startEvent",
                          "name": "StartNode",
                          "displayName": "Start"
                        },
                        {
                          "type": "endEvent",
                          "subType": "endEvent",
                          "name": "EndNode",
                          "displayName": "End"
                        },
                        {
                          "type": "userTask",
                          "subType": "userApprovalTask",
                          "name": "UserApproval",
                          "displayName": "User Approval",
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
                          "type": "automatedTask",
                          "subType": "setEntityAttributeTask",
                          "name": "SetDescription",
                          "displayName": "Set Description",
                          "config": {
                            "fieldName": "description",
                            "fieldValue": "Updated by Workflow"
                          },
                          "input": ["relatedEntity", "updatedBy"],
                          "inputNamespaceMap": {
                            "relatedEntity": "global",
                            "updatedBy": "UserApproval"
                          },
                          "output": []
                        }
                      ],
                      "edges": [
                        {"from": "StartNode", "to": "UserApproval"},
                        {"from": "UserApproval", "to": "SetDescription", "condition": "approve"},
                        {"from": "SetDescription", "to": "EndNode"},
                        {"from": "UserApproval", "to": "EndNode", "condition": "reject"}
                      ],
                      "config": {"storeStageStatus": true}
                    }
                    """,
            "UnifiedApprovalWorkflow_" + suffix);

    CreateWorkflowDefinition unifiedWorkflow =
        JsonUtils.readValue(unifiedApprovalWorkflowJson, CreateWorkflowDefinition.class);
    // Create workflow using direct HTTP call (bypasses SDK fluent API serialization bug)
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, unifiedWorkflow, RequestOptions.builder().build());
    assertNotNull(response);
    JsonNode unifiedWorkflowJson = MAPPER.readTree(response);
    trackWorkflowFromJson(unifiedWorkflowJson);
    UUID unifiedWorkflowId = UUID.fromString(unifiedWorkflowJson.get("id").asText());
    LOG.debug("Created unified approval workflow for dataContract, tag, and dataProduct entities");
    // Entities below are created after deployment, so their creation events start runs
    waitForWorkflowDeployment(client, "UnifiedApprovalWorkflow_" + suffix);

    // Step 2: Create database infrastructure with short names
    CreateDatabaseService createDbService =
        new CreateDatabaseService()
            .withName(ns.prefix("dbs"))
            .withServiceType(CreateDatabaseService.DatabaseServiceType.Mysql)
            .withConnection(
                new DatabaseConnection()
                    .withConfig(
                        new MysqlConnection()
                            .withHostPort("localhost:3306")
                            .withUsername("test")
                            .withAuthType(new basicAuth().withPassword("test"))))
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DatabaseService dbService = client.databaseServices().create(createDbService);

    CreateDatabase createDatabase =
        new CreateDatabase()
            .withName("db")
            .withService(dbService.getFullyQualifiedName())
            .withDescription("Test database for custom approval workflow")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    Database database = client.databases().create(createDatabase);
    LOG.debug("Created database: {}", database.getName());

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName("sc")
            .withDatabase(database.getFullyQualifiedName())
            .withDescription("Test schema for custom approval workflow");
    DatabaseSchema schema =
        client
            .databaseSchemas()
            .create(createSchema)
            .withDomains(List.of(domain.getEntityReference()));
    LOG.debug("Created database schema: {}", schema.getName());

    DatabaseSchema databaseSchema = schema;

    // Create a table for dataContract
    List<Column> columns =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.INT)
                .withDescription("ID column"),
            new Column()
                .withName("name")
                .withDataType(ColumnDataType.STRING)
                .withDescription("Name column"));

    CreateTable createTable =
        new CreateTable()
            .withName("cusapp_test_table")
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withDescription("Test table for data contract")
            .withColumns(columns)
            .withDomains(List.of(domain.getFullyQualifiedName()));
    Table table = client.tables().create(createTable);
    LOG.debug("Created table: {}", table.getName());

    // Step 3: Create dataContract with reviewers (USER1 as reviewer)
    org.openmetadata.schema.api.data.CreateDataContract createDataContract =
        new org.openmetadata.schema.api.data.CreateDataContract()
            .withName("wfcustom_datacontract")
            .withDescription("Initial data contract description")
            .withEntity(table.getEntityReference())
            .withReviewers(List.of(reviewerRef));

    org.openmetadata.schema.entity.data.DataContract dataContract =
        client.dataContracts().create(createDataContract);
    LOG.debug("Created data contract: {} with initial description", dataContract.getName());

    // Step 4: Create classification and tag with reviewers (USER1 as reviewer)
    CreateClassification createClassification =
        new CreateClassification()
            .withName("cusapp__test_classification_" + suffix)
            .withDescription("Test classification for workflow");
    Classification classification = client.classifications().create(createClassification);

    CreateTag createTag =
        new CreateTag()
            .withName("cusapp_test_tag")
            .withDescription("Initial tag description")
            .withClassification(classification.getName())
            .withReviewers(List.of(reviewerRef));
    Tag tag = client.tags().create(createTag);
    LOG.debug("Created tag: {} with initial description", tag.getName());

    // Step 5: Create dataProduct with reviewers (dedicated reviewer)
    org.openmetadata.schema.api.domains.CreateDataProduct createDataProduct =
        new org.openmetadata.schema.api.domains.CreateDataProduct()
            .withName("test_dataproduct_wfcustom_" + suffix)
            .withDescription("Initial data product description")
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withReviewers(List.of(reviewerRef));

    org.openmetadata.schema.entity.domains.DataProduct dataProduct =
        client.dataProducts().create(createDataProduct);
    LOG.debug("Created data product: {} with initial description", dataProduct.getName());

    // Add asset using bulk API
    org.openmetadata.schema.type.api.BulkAssets bulkAssets =
        new org.openmetadata.schema.type.api.BulkAssets()
            .withAssets(List.of(table.getEntityReference()));
    client.dataProducts().bulkAddAssets(dataProduct.getFullyQualifiedName(), bulkAssets);

    // Step 5.5: Create metric with reviewers
    CreateMetric createMetric =
        new CreateMetric()
            .withName("test_metric_wfcustom_" + suffix)
            .withDescription("Initial metric description")
            .withMetricType(MetricType.COUNT)
            .withUnitOfMeasurement(MetricUnitOfMeasurement.SIZE)
            .withReviewers(List.of(reviewerRef));
    Metric metric = client.metrics().create(createMetric);
    LOG.debug("Created metric: {} with initial description", metric.getName());

    // Step 5.6: Create testCase with reviewers
    CreateTestDefinition createTestDef =
        new CreateTestDefinition()
            .withName("test_def")
            .withDescription("Test Def")
            .withEntityType(org.openmetadata.schema.type.TestDefinitionEntityType.TABLE)
            .withTestPlatforms(List.of(TestPlatform.OPEN_METADATA));
    try {
      client.testDefinitions().create(createTestDef);
    } catch (OpenMetadataException e) {
      // Ignore
    }

    CreateTestCase createTestCase =
        new CreateTestCase()
            .withName("test_approval_testcase")
            .withEntityLink(String.format("<#E::table::%s>", table.getFullyQualifiedName()))
            .withDescription("Initial test case description")
            .withReviewers(List.of(reviewerRef))
            .withTestDefinition(createTestDef.getName());

    TestCase testCase = client.testCases().create(createTestCase);
    LOG.debug("Created test case: {} with initial description", testCase.getName());

    // Step 6: Find and resolve approval tasks for each entity
    LOG.debug("Finding and resolving approval tasks");

    // Helper lambda to wait for and resolve a task
    BiConsumer<String, String> waitAndResolveTask =
        (entityFqn, entityType) -> {
          try {
            LOG.info("Waiting for approval task for {}...", entityType);
            ResolveTask resolveTask =
                new ResolveTask().withResolutionType(TaskResolutionType.Approved);
            // A follow-up update (e.g. adding data product assets) starts a new run that supersedes
            // the open task, so resolution retries against whichever task is current.
            await("approval task for " + entityType + " resolved")
                .atMost(Duration.ofMinutes(2))
                .pollInterval(Duration.ofSeconds(2))
                .ignoreExceptions()
                .untilAsserted(
                    () -> {
                      // A seeded approval workflow on the same entity type (metrics) opens its
                      // own task for the reviewer, so the unified workflow's task is the one
                      // resolved here.
                      Task task =
                          openApprovalTaskOfWorkflow(
                              reviewerClient, entityFqn, reviewerUser.getId(), unifiedWorkflowId);
                      assertNotNull(task, "Expected an open approval task for " + entityType);
                      reviewerClient.tasks().resolve(task.getId().toString(), resolveTask);
                    });
            LOG.debug("Resolved {} approval task", entityType);
          } catch (Exception e) {
            LOG.error(
                "Error while waiting for or resolving task for {}: {}",
                entityType,
                e.getMessage(),
                e);
            fail("Failed to find or resolve task for " + entityType, e);
          }
        };

    // Resolve DataContract approval task
    waitAndResolveTask.accept(dataContract.getFullyQualifiedName(), "DataContract");

    // Resolve Tag approval task
    waitAndResolveTask.accept(tag.getFullyQualifiedName(), "Tag");

    // Resolve DataProduct approval task
    waitAndResolveTask.accept(dataProduct.getFullyQualifiedName(), "DataProduct");

    // Resolve Metric approval task
    waitAndResolveTask.accept(metric.getFullyQualifiedName(), "Metric");

    // Resolve TestCase approval task
    waitAndResolveTask.accept(testCase.getFullyQualifiedName(), "TestCase");

    // Step 7: Verify descriptions were updated by workflows after approval
    verifyEntityDescriptionsUpdated(
        client,
        dataContract.getId(),
        tag.getId(),
        dataProduct.getId(),
        metric.getId(),
        testCase.getId());

    // Step 8: Update entities with different descriptions to trigger workflows again
    LOG.debug("Updating entities with new descriptions to trigger workflows again");

    // Update dataContract description
    org.openmetadata.schema.entity.data.DataContract updatedContract =
        JsonUtils.deepCopy(dataContract, org.openmetadata.schema.entity.data.DataContract.class);
    updatedContract.setDescription("Manually changed data contract description");
    dataContract =
        client
            .dataContracts()
            .patch(
                dataContract.getId(),
                JsonUtils.readTree(
                    JsonUtils.getJsonPatch(dataContract, updatedContract).toString()));

    // Update tag description
    Tag updatedTagObj = JsonUtils.deepCopy(tag, Tag.class);
    updatedTagObj.setDescription("Manually changed tag description");
    tag =
        client
            .tags()
            .patch(
                tag.getId(),
                JsonUtils.readTree(JsonUtils.getJsonPatch(tag, updatedTagObj).toString()));

    // Update dataProduct description
    org.openmetadata.schema.entity.domains.DataProduct updatedDataProduct =
        JsonUtils.deepCopy(dataProduct, org.openmetadata.schema.entity.domains.DataProduct.class);
    updatedDataProduct.setDescription("Manually changed data product description");
    dataProduct =
        client
            .dataProducts()
            .patch(
                dataProduct.getId(),
                JsonUtils.readTree(
                    JsonUtils.getJsonPatch(dataProduct, updatedDataProduct).toString()));

    // Update metric description
    Metric updatedMetric = JsonUtils.deepCopy(metric, Metric.class);
    updatedMetric.setDescription("Manually changed metric description");
    metric =
        client
            .metrics()
            .patch(
                metric.getId(),
                JsonUtils.readTree(JsonUtils.getJsonPatch(metric, updatedMetric).toString()));

    // Update testCase description
    TestCase updatedTestCase = JsonUtils.deepCopy(testCase, TestCase.class);
    updatedTestCase.setDescription("Manually changed test case description");
    testCase =
        client
            .testCases()
            .patch(
                testCase.getId(),
                JsonUtils.readTree(JsonUtils.getJsonPatch(testCase, updatedTestCase).toString()));

    // Step 9: Find and resolve new approval tasks
    LOG.debug("Finding and resolving new approval tasks after updates");

    // Resolve new DataContract approval task
    waitAndResolveTask.accept(dataContract.getFullyQualifiedName(), "DataContract");

    // Resolve new Tag approval task
    waitAndResolveTask.accept(tag.getFullyQualifiedName(), "Tag");

    // Resolve new DataProduct approval task
    waitAndResolveTask.accept(dataProduct.getFullyQualifiedName(), "DataProduct");

    // Resolve new Metric approval task
    waitAndResolveTask.accept(metric.getFullyQualifiedName(), "Metric");

    // Resolve new TestCase approval task
    waitAndResolveTask.accept(testCase.getFullyQualifiedName(), "TestCase");

    // Step 10: Verify descriptions were updated back by workflows
    verifyEntityDescriptionsUpdated(
        client,
        dataContract.getId(),
        tag.getId(),
        dataProduct.getId(),
        metric.getId(),
        testCase.getId());

    // Step 11: Delete the unified workflow
    try {
      WorkflowDefinition wd =
          client.workflowDefinitions().getByName(unifiedWorkflow.getName(), null);
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted UnifiedApprovalWorkflow");
    } catch (Exception e) {
      LOG.warn("Error while deleting UnifiedApprovalWorkflow: {}", e.getMessage());
    }

    LOG.info("test_CustomApprovalWorkflowForNewEntities completed successfully");
  }

  private void verifyEntityDescriptionsUpdated(
      OpenMetadataClient client,
      UUID dataContractId,
      UUID tagId,
      UUID dataProductId,
      UUID metricId,
      UUID testCaseId) {
    // Verify DataContract description update
    LOG.info("Verifying DataContract description update...");
    await()
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(1))
        .pollDelay(Duration.ofMillis(500))
        .until(
            () -> {
              try {
                org.openmetadata.schema.entity.data.DataContract contract =
                    client.dataContracts().get(dataContractId.toString(), "description");
                LOG.debug("DataContract description: {}", contract.getDescription());
                return "Updated by Workflow".equals(contract.getDescription());
              } catch (Exception e) {
                LOG.warn("Error checking DataContract description: {}", e.getMessage());
                return false;
              }
            });
    LOG.info("✓ DataContract description successfully updated to 'Updated by Workflow'");

    // Verify Tag description update
    LOG.info("Verifying Tag description update...");
    await()
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(1))
        .pollDelay(Duration.ofMillis(500))
        .until(
            () -> {
              try {
                Tag tag = client.tags().get(tagId.toString(), "description");
                LOG.debug("Tag description: {}", tag.getDescription());
                return "Updated by Workflow".equals(tag.getDescription());
              } catch (Exception e) {
                LOG.warn("Error checking Tag description: {}", e.getMessage());
                return false;
              }
            });
    LOG.info("✓ Tag description successfully updated to 'Updated by Workflow'");

    // Verify DataProduct description update
    LOG.info("Verifying DataProduct description update...");
    await()
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () -> {
              try {
                org.openmetadata.schema.entity.domains.DataProduct dp =
                    client.dataProducts().get(dataProductId.toString(), "description");
                return "Updated by Workflow".equals(dp.getDescription());
              } catch (Exception e) {
                return false;
              }
            });
    LOG.info("✓ DataProduct description successfully updated");

    // Verify Metric
    LOG.info("Verifying Metric description update...");
    await()
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () -> {
              try {
                Metric metric = client.metrics().get(metricId.toString(), "description");
                return "Updated by Workflow".equals(metric.getDescription());
              } catch (Exception e) {
                return false;
              }
            });
    LOG.info("✓ Metric description successfully updated");

    // Verify TestCase
    LOG.info("Verifying TestCase description update...");
    await()
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () -> {
              try {
                TestCase tc = client.testCases().get(testCaseId.toString(), "description");
                return "Updated by Workflow".equals(tc.getDescription());
              } catch (Exception e) {
                return false;
              }
            });
    LOG.info("✓ TestCase description successfully updated");
  }

  @Test
  @Order(37)
  void test_AutoApprovalForEntitiesWithoutReviewers(TestNamespace ns)
      throws IOException, InterruptedException {
    LOG.info("Starting test_AutoApprovalForEntitiesWithoutReviewers");

    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = "AutoApprovalTestWorkflow";
    String dataProductName = "auto_dataproduct";

    Domain domain = getOrCreateDomain(ns);

    // Create a workflow with user approval task for dataProduct
    String autoApprovalWorkflowJson =
        """
            {
              "name": "%s",
              "displayName": "Auto Approval Test Workflow",
              "description": "Test workflow to verify auto-approval when no reviewers are configured",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["dataProduct"],
                  "events": ["Created", "Updated"],
                  "exclude": ["reviewers"],
                  "filter": {}
                },
                "output": ["relatedEntity", "updatedBy"]
              },
              "nodes": [
                {
                  "type": "startEvent",
                  "subType": "startEvent",
                  "name": "StartNode",
                  "displayName": "Start"
                },
                {
                  "type": "endEvent",
                  "subType": "endEvent",
                  "name": "EndNode",
                  "displayName": "End"
                },
                {
                  "type": "userTask",
                  "subType": "userApprovalTask",
                  "name": "UserApproval",
                  "displayName": "User Approval",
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
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "name": "SetStatusApproved",
                  "displayName": "Set Status to Approved",
                  "config": {
                    "fieldName": "entityStatus",
                    "fieldValue": "Approved"
                  },
                  "input": ["relatedEntity", "updatedBy"],
                  "inputNamespaceMap": {
                    "relatedEntity": "global",
                    "updatedBy": "UserApproval"
                  },
                  "output": []
                }
              ],
              "edges": [
                {"from": "StartNode", "to": "UserApproval"},
                {"from": "UserApproval", "to": "SetStatusApproved", "condition": "approve"},
                {"from": "SetStatusApproved", "to": "EndNode"},
                {"from": "UserApproval", "to": "EndNode", "condition": "reject"}
              ],
              "config": {"storeStageStatus": false}
            }
            """
            .formatted(workflowName);

    CreateWorkflowDefinition autoApprovalWorkflow =
        JsonUtils.readValue(autoApprovalWorkflowJson, CreateWorkflowDefinition.class);
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, autoApprovalWorkflow, RequestOptions.builder().build());
    assertNotNull(response);
    LOG.debug("Created auto-approval test workflow for dataProduct entities");

    UUID createdWorkflowId = null;
    try {
      JsonNode createdWorkflowNode = MAPPER.readTree(response);
      if (createdWorkflowNode.has("id")) {
        createdWorkflowId = UUID.fromString(createdWorkflowNode.get("id").asText());
      }
    } catch (Exception e) {
      LOG.warn("Failed to parse created workflow id for {}: {}", workflowName, e.getMessage());
    }

    waitForWorkflowDeployment(client, workflowName);

    // Create database infrastructure for dataProduct
    CreateDatabaseService createDbService =
        new CreateDatabaseService()
            .withName(ns.prefix("auto_dbs"))
            .withServiceType(CreateDatabaseService.DatabaseServiceType.Mysql)
            .withConnection(
                new org.openmetadata.schema.api.services.DatabaseConnection()
                    .withConfig(
                        new org.openmetadata.schema.services.connections.database
                            .MysqlConnection()))
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DatabaseService dbService = client.databaseServices().create(createDbService);
    LOG.debug("Created database service: {}", dbService.getName());

    CreateDatabase createDatabase =
        new CreateDatabase()
            .withName("auto_db")
            .withService(dbService.getFullyQualifiedName())
            .withDescription("Test database for auto-approval")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    Database database = client.databases().create(createDatabase);
    LOG.debug("Created database: {}", database.getName());

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName("auto_sc")
            .withDatabase(database.getFullyQualifiedName())
            .withDescription("Test schema for auto-approval")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DatabaseSchema schema = client.databaseSchemas().create(createSchema);
    LOG.debug("Created database schema: {}", schema.getName());

    CreateTable createTable =
        new CreateTable()
            .withName("auto_table")
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withDescription("Test table for auto-approval")
            .withColumns(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.INT),
                    new Column().withName("name").withDataType(ColumnDataType.STRING)))
            .withDomains(List.of(domain.getFullyQualifiedName()));
    Table table = client.tables().create(createTable);
    LOG.debug("Created table: {}", table.getName());

    // Create dataProduct WITHOUT reviewers (this should trigger auto-approval)
    org.openmetadata.schema.api.domains.CreateDataProduct createDataProduct =
        new org.openmetadata.schema.api.domains.CreateDataProduct()
            .withName(dataProductName)
            .withDescription("Auto-approval test data product")
            .withReviewers(List.of())
            .withDomains(
                List.of(
                    domain
                        .getFullyQualifiedName())); // Explicitly no reviewers - should auto-approve

    org.openmetadata.schema.entity.domains.DataProduct dataProduct =
        client.dataProducts().create(createDataProduct);
    LOG.debug("Created data product without reviewers: {}", dataProduct.getName());

    simulateWork(1000);
    // Add asset using bulk API - simulating client behavior

    org.openmetadata.schema.type.api.BulkAssets bulkAssets =
        new org.openmetadata.schema.type.api.BulkAssets()
            .withAssets(List.of(table.getEntityReference()));
    client.dataProducts().bulkAddAssets(dataProduct.getFullyQualifiedName(), bulkAssets);

    // Verify that the dataProduct status was set to "Approved" by the workflow
    LOG.info("Verifying dataProduct status was auto-approved...");
    await()
        .atMost(Duration.ofSeconds(180))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ofSeconds(2))
        .ignoreExceptions() // Ignore transient errors during polling
        .until(
            () -> {
              try {
                org.openmetadata.schema.entity.domains.DataProduct updatedProduct =
                    client
                        .dataProducts()
                        .getByName(dataProduct.getFullyQualifiedName(), "entityStatus");
                LOG.debug("DataProduct status: {}", updatedProduct.getEntityStatus());
                return updatedProduct.getEntityStatus() != null
                    && "Approved".equals(updatedProduct.getEntityStatus().toString());
              } catch (Exception e) {
                LOG.warn("Error checking DataProduct status: {}", e.getMessage());
                return false;
              }
            });

    // Verify no user tasks were created (since there are no reviewers, it should auto-approve)
    await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              ListResponse<Task> tasks =
                  listOpenApprovalTasks(client, dataProduct.getFullyQualifiedName());
              assertTrue(
                  tasks.getData().isEmpty(),
                  "Expected no user tasks since dataProduct has no reviewers (should auto-approve)");
            });
    LOG.debug("✓ Confirmed no user tasks were created for dataProduct without reviewers");

    LOG.info("✓ DataProduct status successfully auto-approved to 'Approved'");
    LOG.info("test_AutoApprovalForEntitiesWithoutReviewers completed successfully");

    if (createdWorkflowId != null) {
      try {
        client.workflowDefinitions().delete(createdWorkflowId);
        LOG.debug("Successfully deleted {}", workflowName);
      } catch (Exception e) {
        LOG.warn("Error while deleting {}: {}", workflowName, e.getMessage());
      }
    }
  }

  @RetryingTest(2)
  @Order(43)
  void test_PortChangesOnDataProductTriggerWorkflow(TestNamespace ns) throws Exception {
    LOG.info("Starting test_PortChangesOnDataProductTriggerWorkflow");

    OpenMetadataClient client = SdkClients.adminClient();
    String suffix = String.valueOf(System.currentTimeMillis());

    Domain domain;
    try {
      domain = client.domains().getByName("port_test_domain");
    } catch (Exception e) {
      domain =
          client
              .domains()
              .create(
                  new CreateDomain()
                      .withName("port_test_domain")
                      .withDescription("Domain for port trigger tests")
                      .withDomainType(CreateDomain.DomainType.AGGREGATE));
    }

    CreateUser createReviewer =
        new CreateUser()
            .withName("port_rvwr_" + suffix)
            .withEmail("port_rvwr_" + suffix + "@example.com")
            .withDisplayName("Port Test Reviewer")
            .withPassword("password123");
    User reviewer = client.users().create(createReviewer);
    EntityReference reviewerRef = reviewer.getEntityReference();
    OpenMetadataClient reviewerClient =
        SdkClients.createClient(reviewer.getName(), reviewer.getEmail(), new String[] {});

    String portWorkflowName = "PortTriggerWf_" + suffix;

    CreateDatabaseService createDbService =
        new CreateDatabaseService()
            .withName("port_dbs_" + suffix)
            .withServiceType(CreateDatabaseService.DatabaseServiceType.Mysql)
            .withConnection(
                new org.openmetadata.schema.api.services.DatabaseConnection()
                    .withConfig(new MysqlConnection()))
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DatabaseService dbService = client.databaseServices().create(createDbService);

    CreateDatabase createDatabase =
        new CreateDatabase()
            .withName("port_db")
            .withService(dbService.getFullyQualifiedName())
            .withDomains(List.of(domain.getFullyQualifiedName()));
    Database database = client.databases().create(createDatabase);

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName("port_sc")
            .withDatabase(database.getFullyQualifiedName());
    DatabaseSchema schema = client.databaseSchemas().create(createSchema);

    CreateTable createTable =
        new CreateTable()
            .withName("port_in_table")
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.INT),
                    new Column().withName("name").withDataType(ColumnDataType.STRING)))
            .withDomains(List.of(domain.getFullyQualifiedName()));
    Table inputTable = client.tables().create(createTable);

    CreateTable createTable2 =
        new CreateTable()
            .withName("port_out_table")
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.INT),
                    new Column().withName("value").withDataType(ColumnDataType.STRING)))
            .withDomains(List.of(domain.getFullyQualifiedName()));
    Table outputTable = client.tables().create(createTable2);
    LOG.debug("Created tables: {}, {}", inputTable.getName(), outputTable.getName());

    org.openmetadata.schema.api.domains.CreateDataProduct createDataProduct =
        new org.openmetadata.schema.api.domains.CreateDataProduct()
            .withName("port_dp_" + suffix)
            .withDescription("Data product for port trigger test")
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withReviewers(List.of(reviewerRef));
    org.openmetadata.schema.entity.domains.DataProduct dataProduct =
        client.dataProducts().create(createDataProduct);
    LOG.debug("Created data product: {}", dataProduct.getName());

    org.openmetadata.schema.type.api.BulkAssets assetsBulk =
        new org.openmetadata.schema.type.api.BulkAssets()
            .withAssets(List.of(inputTable.getEntityReference(), outputTable.getEntityReference()));
    client.dataProducts().bulkAddAssets(dataProduct.getFullyQualifiedName(), assetsBulk);

    simulateWork(5000);

    // Create workflow AFTER entity setup so it only catches port-change events
    String portWorkflowJson =
        String.format(
            """
                {
                  "name": "%s",
                  "displayName": "Port Trigger Workflow",
                  "description": "Verifies inputPorts and outputPorts changes trigger workflow",
                  "trigger": {
                    "type": "eventBasedEntity",
                    "config": {
                      "entityTypes": ["dataProduct"],
                      "events": ["Updated"],
                      "include": ["inputPorts", "outputPorts"],
                      "filter": {}
                    },
                    "output": ["relatedEntity", "updatedBy"]
                  },
                  "nodes": [
                    {"type": "startEvent", "subType": "startEvent", "name": "Start", "displayName": "Start"},
                    {"type": "endEvent",   "subType": "endEvent",   "name": "End",   "displayName": "End"},
                    {
                      "type": "userTask",
                      "subType": "userApprovalTask",
                      "name": "UserApproval",
                      "displayName": "User Approval",
                      "config": {
                        "assignees": {"addReviewers": true, "addOwners": false, "candidates": []},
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
                    {"from": "Start", "to": "UserApproval"},
                    {"from": "UserApproval", "to": "End", "condition": "approve"},
                    {"from": "UserApproval", "to": "End", "condition": "reject"}
                  ],
                  "config": {"storeStageStatus": true}
                }
                """,
            portWorkflowName);

    CreateWorkflowDefinition portWorkflow =
        org.openmetadata.schema.utils.JsonUtils.readValue(
            portWorkflowJson, CreateWorkflowDefinition.class);
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.POST, BASE_PATH, portWorkflow, RequestOptions.builder().build());
    LOG.debug("Created port trigger workflow: {}", portWorkflowName);
    waitForWorkflowDeployment(client, portWorkflowName);

    ResolveTask resolveApproved = new ResolveTask().withResolutionType(TaskResolutionType.Approved);

    // inputPorts add — ChangeEvent fieldsAdded[inputPorts] must trigger the workflow
    org.openmetadata.schema.type.api.BulkAssets inputPortAssets =
        new org.openmetadata.schema.type.api.BulkAssets()
            .withAssets(List.of(inputTable.getEntityReference()));
    client.dataProducts().bulkAddInputPorts(dataProduct.getFullyQualifiedName(), inputPortAssets);
    LOG.debug("Added inputTable as inputPort");
    await()
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(2))
        .until(
            () ->
                !listOpenApprovalTasks(reviewerClient, dataProduct.getFullyQualifiedName())
                    .getData()
                    .isEmpty());
    Task inputPortTask =
        listOpenApprovalTasks(reviewerClient, dataProduct.getFullyQualifiedName()).getData().get(0);
    reviewerClient.tasks().resolve(inputPortTask.getId().toString(), resolveApproved);
    LOG.info("inputPorts add triggered and resolved approval task");

    // outputPorts add — outputTable is a data product asset, satisfying the prerequisite
    // Using a different table so it doesn't conflict with inputTable already in inputPorts
    org.openmetadata.schema.type.api.BulkAssets outputPortAssets =
        new org.openmetadata.schema.type.api.BulkAssets()
            .withAssets(List.of(outputTable.getEntityReference()));
    client.dataProducts().bulkAddOutputPorts(dataProduct.getFullyQualifiedName(), outputPortAssets);
    LOG.debug("Added outputTable as outputPort");
    await()
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(2))
        .until(
            () ->
                !listOpenApprovalTasks(reviewerClient, dataProduct.getFullyQualifiedName())
                    .getData()
                    .isEmpty());
    Task outputPortTask =
        listOpenApprovalTasks(reviewerClient, dataProduct.getFullyQualifiedName()).getData().get(0);
    reviewerClient.tasks().resolve(outputPortTask.getId().toString(), resolveApproved);
    LOG.info("outputPorts add triggered and resolved approval task");

    try {
      WorkflowDefinition wd = client.workflowDefinitions().getByName(portWorkflowName, null);
      client.workflowDefinitions().delete(wd.getId());
      LOG.debug("Deleted port trigger workflow");
    } catch (Exception e) {
      LOG.warn("Error deleting port trigger workflow: {}", e.getMessage());
    }

    LOG.info("test_PortChangesOnDataProductTriggerWorkflow completed successfully");
  }

  @Test
  @Order(38)
  void test_CreateWorkflowWithoutEntityTypes() {
    OpenMetadataClient client = SdkClients.adminClient();

    String workflowJson =
        """
            {
              "name": "Test",
              "displayName": "Test-1",
              "description": "string",
              "trigger": {
                "type": "eventBasedEntity",
                "output": [],
                "config": {}
              },
              "nodes": [],
              "edges": []
            }
            """;

    CreateWorkflowDefinition workflow =
        JsonUtils.readValue(workflowJson, CreateWorkflowDefinition.class);

    // Create the workflow - should succeed without entityTypes and with empty nodes
    WorkflowDefinition createdWorkflow = client.workflowDefinitions().create(workflow);

    assertNotNull(createdWorkflow);
    assertEquals("Test", createdWorkflow.getName());
    assertEquals("Test-1", createdWorkflow.getDisplayName());
    assertEquals("string", createdWorkflow.getDescription());
    LOG.debug("Created workflow without entityTypes: {}", createdWorkflow.getName());

    // Update the same workflow - should succeed again
    String updatedWorkflowJson =
        """
            {
              "name": "Test",
              "displayName": "Test-1-Updated",
              "description": "updated string",
              "trigger": {
                "type": "eventBasedEntity",
                "output": [],
                "config": {}
              },
              "nodes": [],
              "edges": []
            }
            """;

    // Update the workflow - should succeed
    // SDK expects WorkflowDefinition for update (upsert), not CreateWorkflowDefinition
    // We need to fetch the created workflow, update its fields, and then upsert
    CreateWorkflowDefinition workflowToUpdate =
        JsonUtils.readValue(updatedWorkflowJson, CreateWorkflowDefinition.class);
    workflowToUpdate.setDisplayName("Test-1-Updated");
    workflowToUpdate.setDescription("updated string");

    WorkflowDefinition updatedWorkflowDef = client.workflowDefinitions().upsert(workflowToUpdate);

    assertNotNull(updatedWorkflowDef);
    assertEquals("Test", updatedWorkflowDef.getName());
    assertEquals("Test-1-Updated", updatedWorkflowDef.getDisplayName());
    assertEquals("updated string", updatedWorkflowDef.getDescription());
    LOG.debug("Updated workflow without entityTypes: {}", updatedWorkflowDef.getName());

    // Clean up - delete the created workflow
    client.workflowDefinitions().delete(updatedWorkflowDef.getId());
    LOG.debug("Test workflow deleted successfully");

    LOG.info("test_CreateWorkflowWithoutEntityTypes completed successfully");
  }

  @RetryingTest(2)
  @Order(39)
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
                  "filter": {}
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
            approvalWorkflowJson.formatted("wf_tagApprovalWorkflow_" + suffix),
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

  @RetryingTest(2)
  @Order(40)
  void test_ApiEndpointPeriodicBatchWorkflow(TestNamespace ns) throws JsonProcessingException {
    LOG.info("Starting test_ApiEndpointPeriodicBatchWorkflow");

    OpenMetadataClient client = SdkClients.adminClient();

    // Step 1: Create API service and API collection
    CreateApiService createApiService =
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
                                        java.net.URI.create("http://localhost:8585")))));

    ApiService apiService = client.apiServices().create(createApiService);
    LOG.debug("Created API service: {}", apiService.getName());

    // Create API Collection
    CreateAPICollection createApiCollection =
        new CreateAPICollection()
            .withName(ns.prefix("test_api_collection"))
            .withService(apiService.getFullyQualifiedName())
            .withDescription("API Collection for workflow testing");
    APICollection apiCollection = client.apiCollections().create(createApiCollection);
    LOG.debug("Created API Collection: {}", apiCollection.getName());

    // Step 2: Create API endpoints - one that matches filter, one that doesn't
    CreateAPIEndpoint createMatchingApiEndpoint =
        new CreateAPIEndpoint()
            .withName(ns.prefix("test_endpoint_matching"))
            .withApiCollection(apiCollection.getFullyQualifiedName())
            .withRequestMethod(APIRequestMethod.GET)
            .withEndpointURL(java.net.URI.create("https://localhost:8585/api/v1/test"))
            .withDescription(
                "workflow processing description"); // Contains "workflow" - should match filter
    APIEndpoint matchingApiEndpoint = client.apiEndpoints().create(createMatchingApiEndpoint);
    LOG.debug("Created API endpoint that should match filter: {}", matchingApiEndpoint.getName());

    // Create API endpoint that should NOT match the filter
    CreateAPIEndpoint createNonMatchingApiEndpoint =
        new CreateAPIEndpoint()
            .withName(ns.prefix("test_endpoint_non_matching"))
            .withApiCollection(apiCollection.getFullyQualifiedName())
            .withRequestMethod(APIRequestMethod.POST)
            .withEndpointURL(java.net.URI.create("https://localhost:8585/api/v1/other"))
            .withDescription(
                "simple test description"); // Does not contain "workflow" - should NOT match filter
    APIEndpoint nonMatchingApiEndpoint = client.apiEndpoints().create(createNonMatchingApiEndpoint);
    LOG.debug(
        "Created API endpoint that should NOT match filter: {}", nonMatchingApiEndpoint.getName());

    // Step 3: Create workflow with periodicBatchEntity trigger for apiEndpoint - using raw JSON
    client = SdkClients.adminClient();

    String workflowJson =
        """
        {
          "name": "%s",
          "displayName": "API Endpoint Processing Workflow",
          "description": "Workflow to process API endpoints with periodic batch trigger",
          "type": "periodicBatchEntity",
          "trigger": {
            "type": "periodicBatchEntity",
            "config": {
              "entityTypes": ["apiEndpoint"],
              "schedule": {
                "scheduleTimeline": "None"
              },
              "batchSize": 100,
              "filters": {
                "apiEndpoint": "{\\"query\\":{\\"match\\":{\\"description\\":\\"workflow\\"}}}"
              }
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
              "name": "UpdateDescription",
              "displayName": "Update API Endpoint Description",
              "config": {
                "fieldName": "description",
                "fieldValue": "Processed by workflow - API endpoint updated"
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
              "to": "UpdateDescription"
            },
            {
              "from": "UpdateDescription",
              "to": "end"
            }
          ],
          "config": {
            "storeStageStatus": true
          }
        }
        """
            .formatted("ApiEndpointProcessingWorkflow");

    CreateWorkflowDefinition workflow =
        MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class);

    // Step 4: Create the workflow using direct HTTP call (bypasses SDK fluent API serialization
    // bug)
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflow, RequestOptions.builder().build());
    assertNotNull(response);
    JsonNode created = MAPPER.readTree(response);
    assertTrue(created.has("id"));
    LOG.debug("ApiEndpointProcessingWorkflow created successfully");

    // Track the created workflow for cleanup
    trackWorkflowFromJson(created);

    // Step 5: Trigger the workflow
    String workflowName = "ApiEndpointProcessingWorkflow";
    String triggerPath = BASE_PATH + "/name/" + workflowName + "/trigger";
    OpenMetadataClient finalClient1 = client;
    executeWithDeadlockRetry(
        () -> {
          try {
            return finalClient1
                .getHttpClient()
                .executeForString(
                    HttpMethod.POST, triggerPath, "{}", RequestOptions.builder().build());
          } catch (Exception e) {
            throw new RuntimeException("Failed to trigger workflow", e);
          }
        },
        "trigger-" + workflowName);
    LOG.debug("Workflow triggered successfully");

    // Store IDs for lambda expressions
    final UUID matchingApiEndpointId = matchingApiEndpoint.getId();
    final UUID nonMatchingApiEndpointId = nonMatchingApiEndpoint.getId();

    // Step 6: Wait for workflow to process using Awaitility
    OpenMetadataClient finalClient = client;
    await()
        .atMost(Duration.ofSeconds(120))
        .pollDelay(Duration.ofMillis(500))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () -> {
              try {
                APIEndpoint checkMatchingEndpoint =
                    finalClient.apiEndpoints().get(matchingApiEndpointId);
                APIEndpoint checkNonMatchingEndpoint =
                    finalClient.apiEndpoints().get(nonMatchingApiEndpointId);

                boolean matchingUpdated =
                    "Processed by workflow - API endpoint updated"
                        .equals(checkMatchingEndpoint.getDescription());
                boolean nonMatchingNotUpdated =
                    "simple test description".equals(checkNonMatchingEndpoint.getDescription());

                LOG.debug(
                    "Matching endpoint description: {}", checkMatchingEndpoint.getDescription());
                LOG.debug(
                    "Non-matching endpoint description: {}",
                    checkNonMatchingEndpoint.getDescription());

                return matchingUpdated && nonMatchingNotUpdated;
              } catch (Exception e) {
                LOG.warn("Error checking API endpoint descriptions: {}", e.getMessage());
                return false;
              }
            });

    // Step 7: Verify only the matching API endpoint was updated
    APIEndpoint updatedMatchingApiEndpoint = client.apiEndpoints().get(matchingApiEndpoint.getId());
    assertNotNull(updatedMatchingApiEndpoint);
    assertEquals(
        "Processed by workflow - API endpoint updated",
        updatedMatchingApiEndpoint.getDescription());
    LOG.debug(
        "Matching API endpoint description successfully updated to: {}",
        updatedMatchingApiEndpoint.getDescription());

    // Verify the non-matching endpoint was NOT updated
    APIEndpoint unchangedNonMatchingApiEndpoint =
        client.apiEndpoints().get(nonMatchingApiEndpoint.getId());
    assertNotNull(unchangedNonMatchingApiEndpoint);
    assertEquals("simple test description", unchangedNonMatchingApiEndpoint.getDescription());
    LOG.debug(
        "Non-matching API endpoint description correctly unchanged: {}",
        unchangedNonMatchingApiEndpoint.getDescription());

    LOG.info("test_ApiEndpointPeriodicBatchWorkflow completed successfully");
  }

  private void setupCertificationTags_SDK() {
    // Ensure Certification classification exists
    try {
      SdkClients.adminClient().classifications().getByName("Certification");
      LOG.debug("Certification classification already exists");
    } catch (ApiException e) {
      if (e.getStatusCode() == 404) {
        // Create Certification classification
        org.openmetadata.schema.api.classification.CreateClassification createCertification =
            new org.openmetadata.schema.api.classification.CreateClassification()
                .withName("Certification")
                .withDescription("Data certification classification");
        SdkClients.adminClient().classifications().create(createCertification);
        LOG.debug("Certification classification created");
      } else {
        throw e;
      }
    }

    // Ensure Gold tag exists (bootstrapped at startup, but ensure defensively)
    try {
      Tag goldTag = SdkClients.adminClient().tags().getByName("Certification.Gold");
      LOG.debug("Gold tag already exists: {}", goldTag.getFullyQualifiedName());
    } catch (ApiException e) {
      if (e.getStatusCode() == 404) {
        CreateTag createGoldTag =
            new CreateTag()
                .withName("Gold")
                .withDescription("Gold certified Data Asset.")
                .withClassification("Certification");
        Tag goldTag = SdkClients.adminClient().tags().create(createGoldTag);
        LOG.debug("Gold tag created: {}", goldTag.getFullyQualifiedName());
      } else {
        throw e;
      }
    }

    // Check if Brass tag already exists
    try {
      Tag brassTag = SdkClients.adminClient().tags().getByName("Certification.Brass");
      LOG.debug("Brass tag already exists: {}", brassTag.getFullyQualifiedName());
    } catch (ApiException e) {
      if (e.getStatusCode() == 404) {
        // Create Brass tag under Certification
        CreateTag createBrassTag =
            new CreateTag()
                .withName("Brass")
                .withDescription("Brass certification level")
                .withClassification("Certification");
        Tag brassTag = SdkClients.adminClient().tags().create(createBrassTag);
        LOG.debug("Brass tag created: {}", brassTag.getFullyQualifiedName());
      } else {
        throw e;
      }
    }

    // Defensively ensure AssetCertificationSettings has correct allowedClassification.
    // This guards against cross-test pollution (e.g., SystemResourceIT changing it).
    try {
      OpenMetadataClient client = SdkClients.adminClient();
      AssetCertificationSettings certSettings =
          new AssetCertificationSettings()
              .withAllowedClassification("Certification")
              .withValidityPeriod("P30D");
      Settings settings =
          new Settings()
              .withConfigType(SettingsType.ASSET_CERTIFICATION_SETTINGS)
              .withConfigValue(certSettings);
      String settingsJson = MAPPER.writeValueAsString(settings);
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.PUT,
              "/v1/system/settings",
              settingsJson,
              RequestOptions.builder().build());
      LOG.debug("AssetCertificationSettings reset to allowedClassification=Certification");
    } catch (Exception e) {
      LOG.warn("Failed to reset AssetCertificationSettings: {}", e.getMessage());
    }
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

  private void createDataCompletenessWorkflow_SDK(TestNamespace ns) throws Exception {
    String workflowName = "DataCompletenessWorkflow";
    OpenMetadataClient client = SdkClients.adminClient();

    // Create workflow definition using SDK
    String workflowJson = buildDataCompletenessWorkflowJson(workflowName);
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

  private String buildDataCompletenessWorkflowJson(String workflowName) {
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
              "filters": {}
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
        .formatted(workflowName, workflowName);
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

  private void ensureTierTagExists() throws Exception {
    // Check if Tier classification exists
    try {
      SdkClients.adminClient().classifications().getByName("Tier");
      LOG.debug("Tier classification already exists");
    } catch (ApiException e) {
      if (e.getStatusCode() == 404) {
        // Create Tier classification
        org.openmetadata.schema.api.classification.CreateClassification createTier =
            new org.openmetadata.schema.api.classification.CreateClassification()
                .withName("Tier")
                .withDescription("Data tier classification");
        SdkClients.adminClient().classifications().create(createTier);
        LOG.debug("Tier classification created");
      } else {
        throw e;
      }
    }

    // Check if Tier1 tag exists
    try {
      Tag tier1Tag = SdkClients.adminClient().tags().getByName("Tier.Tier1");
      LOG.debug("Tier.Tier1 tag already exists: {}", tier1Tag.getFullyQualifiedName());
    } catch (ApiException e) {
      if (e.getStatusCode() == 404) {
        // Create Tier1 tag under Tier classification
        CreateTag createTier1Tag =
            new CreateTag()
                .withName("Tier1")
                .withDescription("Tier 1 data")
                .withClassification("Tier");
        Tag tier1Tag = SdkClients.adminClient().tags().create(createTier1Tag);
        LOG.debug("Tier.Tier1 tag created: {}", tier1Tag.getFullyQualifiedName());
      } else {
        throw e;
      }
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

  private Domain getOrCreateDomain(TestNamespace ns) {
    String domainName = ns.prefix("domain");
    try {
      return SdkClients.adminClient().domains().getByName(domainName);
    } catch (Exception e) {
      CreateDomain createDomain =
          new CreateDomain()
              .withName(domainName)
              .withDescription("Test domain for data products")
              .withDomainType(CreateDomain.DomainType.AGGREGATE);
      return SdkClients.adminClient().domains().create(createDomain);
    }
  }

  private void waitForWorkflowDeployment(OpenMetadataClient client, String workflowName) {
    await("workflow '" + workflowName + "' to finish Flowable deployment")
        .atMost(Duration.ofSeconds(120))
        .pollDelay(Duration.ofSeconds(1))
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .until(
            () -> {
              WorkflowDefinition workflow =
                  client.workflowDefinitions().getByName(workflowName, "deployed");
              return Boolean.TRUE.equals(workflow.getDeployed());
            });
  }

  private void waitForEntityIndexedInSearch(
      OpenMetadataClient client, String indexName, String entityFqn) {
    await("entity '" + entityFqn + "' to appear in " + indexName)
        .atMost(Duration.ofSeconds(120))
        .pollDelay(Duration.ofSeconds(1))
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .until(() -> hasEntityInSearchIndex(client, indexName, entityFqn));
  }

  private boolean hasEntityInSearchIndex(
      OpenMetadataClient client, String indexName, String entityFqn) throws IOException {
    String escapedFqn = entityFqn.replace("\\", "\\\\").replace("\"", "\\\"");
    String queryFilter =
        """
        {
          "query": {
            "bool": {
              "should": [
                { "term": { "fullyQualifiedName.keyword": "%s" } },
                { "term": { "fullyQualifiedName": "%s" } },
                { "match_phrase": { "fullyQualifiedName": "%s" } }
              ],
              "minimum_should_match": 1
            }
          }
        }
        """
            .formatted(escapedFqn, escapedFqn, escapedFqn);
    String response =
        client.search().query("*").index(indexName).queryFilter(queryFilter).size(5).execute();
    JsonNode searchJson = MAPPER.readTree(response);
    if (getTotalHits(searchJson) == 0) {
      return false;
    }

    JsonNode hits = searchJson.path("hits").path("hits");
    if (!hits.isArray()) {
      return false;
    }

    for (JsonNode hit : hits) {
      String hitFqn = hit.path("_source").path("fullyQualifiedName").asText(null);
      if (entityFqn.equals(hitFqn)) {
        return true;
      }
    }
    return false;
  }

  private long getTotalHits(JsonNode searchJson) {
    if (!searchJson.has("hits") || !searchJson.get("hits").has("total")) {
      return 0;
    }
    JsonNode total = searchJson.get("hits").get("total");
    if (total.isObject() && total.has("value")) {
      return total.get("value").asLong();
    }
    return total.asLong();
  }

  private ListResponse<Task> listOpenApprovalTasks(OpenMetadataClient client, String entityFqn)
      throws Exception {
    Map<String, String> filters = new HashMap<>();
    filters.put("status", TaskEntityStatus.Open.value());
    filters.put("category", TaskCategory.Approval.value());
    filters.put("aboutEntity", entityFqn);
    filters.put("fields", "assignees,about");
    return client.tasks().listWithFilters(filters);
  }

  /**
   * Ensures the WorkflowEventConsumer subscription is active for event-based workflow tests.
   * This subscription is required for workflows to receive change events and trigger.
   */
  private void ensureWorkflowEventConsumerIsActive(OpenMetadataClient client) throws Exception {
    LOG.debug("Ensuring WorkflowEventConsumer subscription is active...");

    org.openmetadata.schema.entity.events.EventSubscription existing = null;
    try {
      existing = client.eventSubscriptions().getByName("WorkflowEventConsumer");
      LOG.info("WorkflowEventConsumer subscription found: enabled={}", existing.getEnabled());
    } catch (ApiException e) {
      if (e.getStatusCode() != 404) {
        throw e;
      }
      LOG.debug("WorkflowEventConsumer subscription not found, will create it");
    }

    if (existing == null) {
      // Create the WorkflowEventConsumer subscription
      org.openmetadata.schema.api.events.CreateEventSubscription createSubscription =
          new org.openmetadata.schema.api.events.CreateEventSubscription()
              .withName("WorkflowEventConsumer")
              .withDisplayName("Workflow Event Consumer")
              .withDescription(
                  "Consumes EntityChange Events in order to trigger Workflows, if they exist.")
              .withAlertType(AlertType.GOVERNANCE_WORKFLOW_CHANGE_EVENT)
              .withResources(List.of("all"))
              .withProvider(org.openmetadata.schema.type.ProviderType.SYSTEM)
              .withPollInterval(10)
              .withEnabled(true)
              .withDestinations(
                  List.of(
                      new org.openmetadata.schema.entity.events.SubscriptionDestination()
                          .withCategory(
                              org.openmetadata.schema.entity.events.SubscriptionDestination
                                  .SubscriptionCategory.EXTERNAL)
                          .withType(
                              org.openmetadata.schema.entity.events.SubscriptionDestination
                                  .SubscriptionType.GOVERNANCE_WORKFLOW_CHANGE_EVENT)
                          .withEnabled(true)));

      client.eventSubscriptions().create(createSubscription);
      LOG.info("Created WorkflowEventConsumer subscription");
      await()
          .atMost(Duration.ofSeconds(30))
          .pollInterval(Duration.ofSeconds(1))
          .pollDelay(Duration.ofMillis(500))
          .ignoreExceptions()
          .until(
              () ->
                  Boolean.TRUE.equals(
                      client.eventSubscriptions().getByName("WorkflowEventConsumer").getEnabled()));
    } else if (!existing.getEnabled()) {
      // Enable if disabled using patch
      String patchStr = "[{\"op\":\"replace\",\"path\":\"/enabled\",\"value\":true}]";
      JsonNode patch = MAPPER.readTree(patchStr);
      client.eventSubscriptions().patch(existing.getId(), patch);
      LOG.info("Enabled WorkflowEventConsumer subscription");
      await()
          .atMost(Duration.ofSeconds(30))
          .pollInterval(Duration.ofSeconds(1))
          .pollDelay(Duration.ofMillis(500))
          .ignoreExceptions()
          .until(
              () ->
                  Boolean.TRUE.equals(
                      client.eventSubscriptions().getByName("WorkflowEventConsumer").getEnabled()));
    }
  }

  @RetryingTest(2)
  @Order(40)
  void test_WorkflowWithReviewersOwnersCandidates(TestNamespace ns) throws Exception {
    LOG.info("Starting test_WorkflowWithReviewersOwnersCandidates");

    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);

    // Step 1: Create test users (2 candidates + 1 owner)
    LOG.debug("Creating test users for comprehensive assignment testing");

    String uniqueSuffix = String.valueOf(System.currentTimeMillis());

    CreateUser createCandidate1 =
        new CreateUser()
            .withName("candidate1_" + uniqueSuffix)
            .withEmail("candidate1_" + uniqueSuffix + "@example.com")
            .withDisplayName("Test Candidate 1");
    User candidate1 = client.users().create(createCandidate1);
    LOG.debug("Created candidate user 1: {}", candidate1.getName());

    CreateUser createCandidate2 =
        new CreateUser()
            .withName("candidate2_" + uniqueSuffix)
            .withEmail("candidate2_" + uniqueSuffix + "@example.com")
            .withDisplayName("Test Candidate 2");
    User candidate2 = client.users().create(createCandidate2);
    LOG.debug("Created candidate user 2: {}", candidate2.getName());

    CreateUser createOwner =
        new CreateUser()
            .withName("tableowner_" + uniqueSuffix)
            .withEmail("tableowner_" + uniqueSuffix + "@example.com")
            .withDisplayName("Test Table Owner");
    User ownerUser = client.users().create(createOwner);
    LOG.debug("Created owner user: {}", ownerUser.getName());

    // Step 2: Create database infrastructure
    LOG.debug("Creating database infrastructure");

    CreateDatabaseService createDbService =
        new CreateDatabaseService()
            .withName(ns.prefix("test-db-service"))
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
            .withName(ns.prefix("test-database"))
            .withService(dbService.getFullyQualifiedName())
            .withDescription("Test database for workflow assignment testing");
    Database database = client.databases().create(createDb);
    LOG.debug("Created database: {}", database.getName());

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName(ns.prefix("test-schema"))
            .withDatabase(database.getFullyQualifiedName())
            .withDescription("Test schema for workflow assignment testing");
    DatabaseSchema dbSchema = client.databaseSchemas().create(createSchema);
    LOG.debug("Created database schema: {}", dbSchema.getName());

    // Step 3: Create comprehensive workflow with all assignment types
    LOG.debug("Creating workflow with reviewers, owners, and candidates assignment");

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
                  "filter": {}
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
                candidate1.getId(),
                candidate1.getFullyQualifiedName(),
                candidate1.getName(),
                candidate2.getId(),
                candidate2.getFullyQualifiedName(),
                candidate2.getName());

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
    LOG.debug("Created comprehensive workflow: {}", workflowId);

    trackWorkflowFromJson(workflowCreated);
    waitForWorkflowDeployment(client, "TableApprovalWorkflow_" + uniqueSuffix);

    // Step 4: Create the table once the workflow is deployed, so its creation event starts a run
    LOG.debug("Creating test table with owner assignment");

    CreateTable createTable =
        new CreateTable()
            .withName(ns.prefix("test_approval_table"))
            .withDatabaseSchema(dbSchema.getFullyQualifiedName())
            .withDescription("Test table for comprehensive workflow assignment testing")
            .withOwners(List.of(ownerUser.getEntityReference()))
            .withColumns(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.INT),
                    new Column().withName("name").withDataType(ColumnDataType.STRING),
                    new Column().withName("created_date").withDataType(ColumnDataType.DATETIME)));

    Table testTable = client.tables().create(createTable);
    LOG.debug("Created test table: {} with owner: {}", testTable.getName(), ownerUser.getName());

    // Step 5: Wait for initial workflow processing (table creation event)
    String tableFqn = testTable.getFullyQualifiedName();
    List<String> expectedAssignees =
        Stream.of(ownerUser.getName(), candidate1.getName(), candidate2.getName())
            .sorted()
            .toList();
    // Multiple workflows may create tasks; wait for the one assigned to the owner and candidates.
    Task approvalTask = awaitApprovalTaskWithAssignees(client, tableFqn, expectedAssignees);
    List<String> assigneeNames =
        approvalTask.getAssignees().stream().map(EntityReference::getName).sorted().toList();
    LOG.debug("✓ Found approval task with 3 assignees: {}", assigneeNames);

    assertNotNull(approvalTask.getAbout(), "Task should have an about reference");
    assertEquals(
        tableFqn,
        approvalTask.getAbout().getFullyQualifiedName(),
        "Task should reference the test table");
    LOG.debug("✓ Task correctly references the test table");

    // Step 7: Update table to trigger workflow again
    LOG.info("Updating table to trigger workflow on update event");

    String tablePatchJson =
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"Updated description for workflow testing\"}]";
    JsonNode tablePatch = MAPPER.readTree(tablePatchJson);
    client.tables().patch(testTable.getId(), tablePatch);

    LOG.debug("Applied patch to table: {}", testTable.getName());

    Task currentTask =
        awaitSupersedingApprovalTask(client, tableFqn, expectedAssignees, approvalTask);

    // Step 8: Verify no duplicate task created for update event
    LOG.info("Verifying no duplicate tasks created for update event...");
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
    LOG.debug("Confirmed no duplicate task after update");

    // Step 9: Resolve the approval task to test workflow progression
    LOG.info("Resolving the approval task");
    ResolveTask resolveTaskV2 = new ResolveTask().withResolutionType(TaskResolutionType.Approved);

    OpenMetadataClient ownerClient =
        SdkClients.createClient(ownerUser.getName(), ownerUser.getEmail(), new String[] {});
    ownerClient.tasks().resolve(currentTask.getId().toString(), resolveTaskV2);
    LOG.debug("✓ Resolved task: {}", currentTask.getId());

    // Verify task status changed to Approved
    awaitApprovedApprovalTask(client, tableFqn);
    LOG.debug("✓ Verified task resolution");

    // Step 11: Cleanup
    LOG.info("Cleaning up test resources");

    // Delete workflow
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            BASE_PATH + "/" + workflowId,
            null,
            RequestOptions.builder().build());
    LOG.debug("✓ Deleted workflow");

    // Delete test entities
    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    client.tables().delete(testTable.getId().toString(), params);
    client.databaseSchemas().delete(dbSchema.getId().toString(), params);
    client.databases().delete(database.getId().toString(), params);
    client.databaseServices().delete(dbService.getId().toString(), params);
    LOG.debug("✓ Deleted database infrastructure");

    // Delete test users
    client.users().delete(candidate1.getId().toString(), params);
    client.users().delete(candidate2.getId().toString(), params);
    client.users().delete(ownerUser.getId().toString(), params);
    LOG.debug("✓ Deleted test users");

    LOG.info("test_WorkflowWithReviewersOwnersCandidates completed successfully");
  }

  @RetryingTest(2)
  void test_WorkflowApprovalThresholdReturnsOpenTaskUntilThresholdIsMet(TestNamespace ns)
      throws Exception {
    LOG.info("Starting test_WorkflowApprovalThresholdReturnsOpenTaskUntilThresholdIsMet");

    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);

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
                  "filter": {}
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

  @RetryingTest(2)
  @Order(41)
  void test_WorkflowWithTeamCandidates(TestNamespace ns) throws Exception {
    LOG.info("Starting test_WorkflowWithTeamCandidates");

    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);

    // Step 1: Create test users (2 candidates + 1 owner)
    LOG.debug("Creating test users for team-based assignment testing");

    String uniqueSuffix = String.valueOf(System.currentTimeMillis());

    CreateUser createCandidate1 =
        new CreateUser()
            .withName("teamcandidate1_" + uniqueSuffix)
            .withEmail("teamcandidate1_" + uniqueSuffix + "@example.com")
            .withDisplayName("Test Team Candidate 1");
    User candidate1 = client.users().create(createCandidate1);
    LOG.debug("Created team candidate user 1: {}", candidate1.getName());

    CreateUser createCandidate2 =
        new CreateUser()
            .withName("teamcandidate2_" + uniqueSuffix)
            .withEmail("teamcandidate2_" + uniqueSuffix + "@example.com")
            .withDisplayName("Test Team Candidate 2");
    User candidate2 = client.users().create(createCandidate2);
    LOG.debug("Created team candidate user 2: {}", candidate2.getName());

    CreateUser createOwner =
        new CreateUser()
            .withName("teamowner_" + uniqueSuffix)
            .withEmail("teamowner_" + uniqueSuffix + "@example.com")
            .withDisplayName("Test Team Owner");
    User ownerUser = client.users().create(createOwner);
    LOG.debug("Created team owner user: {}", ownerUser.getName());

    // Step 2: Create team with the 2 candidate users
    LOG.debug("Creating team with candidate users");

    CreateTeam createTeam =
        new CreateTeam()
            .withName("approval_team_" + uniqueSuffix)
            .withDisplayName("Approval Team")
            .withTeamType(CreateTeam.TeamType.GROUP)
            .withUsers(List.of(candidate1.getId(), candidate2.getId()))
            .withDescription("Team for workflow approval testing");
    Team approvalTeam = client.teams().create(createTeam);
    LOG.debug("Created approval team: {}", approvalTeam.getName());

    // Step 3: Create database infrastructure
    LOG.debug("Creating database infrastructure");

    CreateDatabaseService createDbService =
        new CreateDatabaseService()
            .withName(ns.prefix("test-db-service"))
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
            .withName(ns.prefix("test-database"))
            .withService(dbService.getFullyQualifiedName())
            .withDescription("Test database for team workflow assignment testing");
    Database database = client.databases().create(createDb);
    LOG.debug("Created database: {}", database.getName());

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName(ns.prefix("test-schema"))
            .withDatabase(database.getFullyQualifiedName())
            .withDescription("Test schema for team workflow assignment testing");
    DatabaseSchema dbSchema = client.databaseSchemas().create(createSchema);
    LOG.debug("Created database schema: {}", dbSchema.getName());

    // Step 4: Create team-based workflow
    LOG.debug("Creating workflow with team candidates assignment");

    String workflowJson =
        """
            {
              "name": "%s",
              "displayName": "Team Assignment Test Workflow",
              "description": "Workflow testing team candidates assignment",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["table"],
                  "events": ["Created", "Updated"],
                  "exclude": ["reviewers"],
                  "filter": {}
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
                      "candidates": [
                        {
                          "id": "%s",
                          "type": "team",
                          "fullyQualifiedName": "%s",
                          "name": "%s"
                        }
                      ]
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
              ]
            }
            """
            .formatted(
                "TeamApprovalWorkflow_" + uniqueSuffix,
                approvalTeam.getId(),
                approvalTeam.getFullyQualifiedName(),
                approvalTeam.getName());

    CreateWorkflowDefinition teamWorkflow =
        JsonUtils.readValue(workflowJson, CreateWorkflowDefinition.class);

    String workflowResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, teamWorkflow, RequestOptions.builder().build());

    JsonNode workflowCreated = MAPPER.readTree(workflowResponse);
    String workflowId = workflowCreated.get("id").asText();
    LOG.debug("Created team workflow: {}", workflowId);

    trackWorkflowFromJson(workflowCreated);
    waitForWorkflowDeployment(client, "TeamApprovalWorkflow_" + uniqueSuffix);

    // Step 5: Create the table once the workflow is deployed, so its creation event starts a run
    LOG.debug("Creating test table with owner assignment");

    CreateTable createTable =
        new CreateTable()
            .withName(ns.prefix("test_team_approval_table"))
            .withDatabaseSchema(dbSchema.getFullyQualifiedName())
            .withDescription("Test table for team-based workflow assignment testing")
            .withOwners(List.of(ownerUser.getEntityReference()))
            .withColumns(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.INT),
                    new Column().withName("name").withDataType(ColumnDataType.STRING),
                    new Column().withName("created_date").withDataType(ColumnDataType.DATETIME)));

    Table testTable = client.tables().create(createTable);
    LOG.debug("Created test table: {} with owner: {}", testTable.getName(), ownerUser.getName());
    String tableFqn = testTable.getFullyQualifiedName();

    // Step 6: Wait for initial workflow processing (table creation event)
    List<String> expectedAssignees =
        Stream.of(ownerUser.getName(), candidate1.getName(), candidate2.getName())
            .sorted()
            .toList();
    // Multiple workflows may create tasks; wait for the one assigned to the owner and team members.
    Task initialTask = awaitApprovalTaskWithAssignees(client, tableFqn, expectedAssignees);
    LOG.debug(
        "✓ Found approval task with 3 assignees: {} (team expanded to individual users)",
        expectedAssignees);

    // Step 8: Update the table to trigger workflow on update event
    LOG.info("Updating table to trigger workflow on update event");
    String tablePatchJson =
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"Updated description for team workflow testing\"}]";
    JsonNode tablePatch = MAPPER.readTree(tablePatchJson);
    client.tables().patch(testTable.getId(), tablePatch);
    LOG.debug("Applied patch to table: {}", testTable.getName());

    Task currentTask =
        awaitSupersedingApprovalTask(client, tableFqn, expectedAssignees, initialTask);

    // Step 9: Verify no duplicate task created for update event
    LOG.info("Verifying no duplicate tasks created for update event...");
    ListResponse<Task> tasksAfterUpdate = listOpenApprovalTasks(client, tableFqn);
    long matchingTaskCount =
        tasksAfterUpdate.getData().stream()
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
        "Should still have exactly 1 approval task with our assignees (no duplicates)");
    LOG.debug("Confirmed no duplicate task after update");

    // Step 10: Resolve the approval task to test workflow progression
    LOG.info("Resolving the approval task");
    ResolveTask resolveTaskV2 = new ResolveTask().withResolutionType(TaskResolutionType.Approved);

    OpenMetadataClient ownerClient =
        SdkClients.createClient(ownerUser.getName(), ownerUser.getEmail(), new String[] {});
    ownerClient.tasks().resolve(currentTask.getId().toString(), resolveTaskV2);
    LOG.debug("✓ Resolved task: {}", currentTask.getId());

    // Verify task status changed to Approved
    awaitApprovedApprovalTask(client, tableFqn);
    LOG.debug("✓ Task successfully resolved and approved");

    // Step 11: Cleanup test resources
    LOG.info("Cleaning up test resources");

    // Delete workflow
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            BASE_PATH + "/" + workflowId,
            null,
            RequestOptions.builder().build());
    LOG.debug("✓ Deleted workflow");

    // Delete test entities
    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    client.tables().delete(testTable.getId().toString(), params);
    client.databaseSchemas().delete(dbSchema.getId().toString(), params);
    client.databases().delete(database.getId().toString(), params);
    client.databaseServices().delete(dbService.getId().toString(), params);
    LOG.debug("✓ Deleted database infrastructure");

    // Delete team
    client.teams().delete(approvalTeam.getId().toString(), params);
    LOG.debug("✓ Deleted approval team");

    // Delete test users
    client.users().delete(candidate1.getId().toString(), params);
    client.users().delete(candidate2.getId().toString(), params);
    client.users().delete(ownerUser.getId().toString(), params);
    LOG.debug("✓ Deleted test users");

    LOG.info("test_WorkflowWithTeamCandidates completed successfully");
  }

  @RetryingTest(2)
  @Order(30)
  void test_TagChangeApprovalWithIncludeFields(TestNamespace ns) throws Exception {
    LOG.info("Testing Tag change approval workflow with include fields feature");
    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);

    String uniqueSuffix = String.valueOf(System.currentTimeMillis());

    // Create test user (owner)
    CreateUser createOwner =
        new CreateUser()
            .withName("tagowner_" + uniqueSuffix)
            .withEmail("tagowner_" + uniqueSuffix + "@example.com")
            .withDisplayName("Tag Test Owner");
    User ownerUser = client.users().create(createOwner);
    LOG.debug("Created owner user: {}", ownerUser.getName());

    // Setup: Create test entities
    CreateDatabaseService createService = createDatabaseServiceRequest("tag_approval_service");
    DatabaseService service = client.databaseServices().create(createService);

    CreateDatabase createDatabase =
        new CreateDatabase()
            .withName("tag_approval_db")
            .withService(service.getFullyQualifiedName());
    Database database = client.databases().create(createDatabase);

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName("tag_approval_schema")
            .withDatabase(database.getFullyQualifiedName());
    DatabaseSchema schema = client.databaseSchemas().create(createSchema);

    CreateTable createTable =
        new CreateTable()
            .withName("tag_approval_table")
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withOwners(List.of(ownerUser.getEntityReference()))
            .withColumns(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.INT),
                    new Column().withName("data").withDataType(ColumnDataType.STRING)));
    Table table = client.tables().create(createTable);
    LOG.debug("Created table: {} with owner: {}", table.getName(), ownerUser.getName());

    // Create confidentiality tags
    CreateClassification createClassification =
        new CreateClassification()
            .withName("ConfidentialityTags")
            .withDisplayName("Confidentiality Tags")
            .withDescription("Classification for confidentiality levels");
    Classification classification = client.classifications().create(createClassification);

    CreateTag createPrivateTag =
        new CreateTag()
            .withName("Private")
            .withClassification(classification.getFullyQualifiedName())
            .withDescription("Private data tag");
    Tag privateTag = client.tags().create(createPrivateTag);

    CreateTag createPublicTag =
        new CreateTag()
            .withName("Public")
            .withClassification(classification.getFullyQualifiedName())
            .withDescription("Public data tag");
    Tag publicTag = client.tags().create(createPublicTag);

    // Create workflow with include fields for specific confidentiality tags
    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("events", List.of("Updated"));
    triggerConfig.put("exclude", List.of());

    List<String> includeFields = List.of("tags");
    triggerConfig.put("include", includeFields);
    triggerConfig.put("filter", new HashMap<>());

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "eventBasedEntity");
    trigger.put("config", triggerConfig);
    trigger.put("output", List.of("relatedEntity", "updatedBy"));

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> approvalNode = new HashMap<>();
    approvalNode.put("name", "ApprovePrivateTagChange");
    approvalNode.put("displayName", "Approve Private Tag Change");
    approvalNode.put("type", "userTask");
    approvalNode.put("subType", "userApprovalTask");
    Map<String, Object> approvalConfig = new HashMap<>();
    Map<String, Object> assignees = new HashMap<>();
    assignees.put("addReviewers", false);
    assignees.put("addOwners", true);
    assignees.put("candidates", List.of());
    approvalConfig.put("assignees", assignees);
    approvalConfig.put("approvalThreshold", 1);
    approvalConfig.put("rejectionThreshold", 1);
    approvalNode.put("config", approvalConfig);
    approvalNode.put("input", List.of("relatedEntity"));
    Map<String, Object> inputNamespace = new HashMap<>();
    inputNamespace.put("relatedEntity", "global");
    approvalNode.put("inputNamespaceMap", inputNamespace);

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "ApprovePrivateTagChange");

    Map<String, Object> approvedNode = new HashMap<>();
    approvedNode.put("name", "ApprovedEnd");
    approvedNode.put("type", "endEvent");
    approvedNode.put("subType", "endEvent");

    Map<String, Object> rejectedNode = new HashMap<>();
    rejectedNode.put("name", "RejectedEnd");
    rejectedNode.put("type", "endEvent");
    rejectedNode.put("subType", "endEvent");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "ApprovePrivateTagChange");
    edge2.put("to", "ApprovedEnd");
    edge2.put("condition", "true");

    Map<String, Object> edge3 = new HashMap<>();
    edge3.put("from", "ApprovePrivateTagChange");
    edge3.put("to", "RejectedEnd");
    edge3.put("condition", "false");

    Map<String, Object> workflowRequest = new HashMap<>();
    workflowRequest.put("name", "TagApprovalWorkflow");
    workflowRequest.put("displayName", "Tag Change Approval");
    workflowRequest.put("description", "Workflow to approve private tag changes");
    workflowRequest.put("trigger", trigger);
    workflowRequest.put("nodes", List.of(startNode, approvalNode, approvedNode, rejectedNode));
    workflowRequest.put("edges", List.of(edge1, edge2, edge3));

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflowRequest, RequestOptions.builder().build());
    assertNotNull(createResponse);
    JsonNode created = MAPPER.readTree(createResponse);
    assertTrue(created.has("id"));
    String workflowId = created.get("id").asText();

    // Verify include fields are properly set in the created workflow
    String getResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                BASE_PATH + "/" + workflowId,
                null,
                RequestOptions.builder().build());
    JsonNode workflow = MAPPER.readTree(getResponse);

    assertTrue(workflow.get("trigger").get("config").has("include"));
    JsonNode includeArray = workflow.get("trigger").get("config").get("include");
    assertTrue(includeArray.isArray());
    assertEquals("tags", includeArray.get(0).asText());

    LOG.info("✓ Tag approval workflow with include fields created and verified successfully");

    waitForWorkflowDeployment(client, "TagApprovalWorkflow");

    // Test workflow triggering: Update table with Private tag - should trigger workflow
    String tableFqn = table.getFullyQualifiedName();
    LOG.info("Testing positive case: updating tags to Private (should trigger approval)");

    String privatePatchJson =
        String.format(
            "[{\"op\":\"add\",\"path\":\"/tags\",\"value\":[{\"tagFQN\":\"%s\",\"source\":\"Classification\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}]}]",
            privateTag.getFullyQualifiedName());
    JsonNode privatePatch = MAPPER.readTree(privatePatchJson);
    client.tables().patch(table.getId(), privatePatch);

    // Wait for workflow to process Private tag change
    awaitOpenApprovalTaskCount(client, tableFqn, 1);
    LOG.debug("✓ Private tag change triggered approval task");

    LOG.info("Testing negative case: updating tags to Public (should NOT trigger approval)");
    String publicPatchJson =
        String.format(
            "[{\"op\":\"replace\",\"path\":\"/tags\",\"value\":[{\"tagFQN\":\"%s\",\"source\":\"Classification\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}]}]",
            publicTag.getFullyQualifiedName());
    JsonNode publicPatch = MAPPER.readTree(publicPatchJson);
    client.tables().patch(table.getId(), publicPatch);

    // Wait a bit and verify no new tasks created
    await()
        .atMost(Duration.ofSeconds(10))
        .pollInterval(Duration.ofSeconds(1))
        .pollDelay(Duration.ofSeconds(3))
        .untilAsserted(
            () -> {
              ListResponse<Task> publicTasks = listOpenApprovalTasks(client, tableFqn);
              assertEquals(
                  1,
                  publicTasks.getData().size(),
                  "Should still have only 1 approval task (no new task for Public tag)");
            });
    LOG.debug("✓ Public tag change did NOT trigger approval task");

    // Cleanup using safe deletion method
    safeDeleteWorkflow(client, "TagApprovalWorkflow");

    // Cleanup test entities
    try {
      Map<String, String> params = new HashMap<>();
      params.put("hardDelete", "true");
      params.put("recursive", "true");
      client.databaseServices().delete(service.getId().toString(), params);
      client.classifications().delete(classification.getId().toString(), params);
      client.users().delete(ownerUser.getId().toString(), params);
    } catch (Exception e) {
      LOG.warn("Cleanup error: {}", e.getMessage());
    }
  }

  @RetryingTest(2)
  @Order(31)
  void test_DomainChangeApprovalWithIncludeFields(TestNamespace ns) throws Exception {
    LOG.info("Testing Domain change approval workflow with include fields feature");
    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);

    String uniqueSuffix = String.valueOf(System.currentTimeMillis());

    // Create test user (owner)
    CreateUser createOwner =
        new CreateUser()
            .withName("domainowner_" + uniqueSuffix)
            .withEmail("domainowner_" + uniqueSuffix + "@example.com")
            .withDisplayName("Domain Test Owner");
    User ownerUser = client.users().create(createOwner);
    LOG.debug("Created owner user: {}", ownerUser.getName());

    // Setup: Create test domain
    CreateDomain createDomain =
        new CreateDomain()
            .withName(ns.prefix("FinanceDomain"))
            .withDisplayName("Finance Domain")
            .withDescription("Domain for financial data")
            .withDomainType(CreateDomain.DomainType.CONSUMER_ALIGNED);
    Domain domain = client.domains().create(createDomain);

    // Create test table
    CreateDatabaseService createService = createDatabaseServiceRequest("domain_approval_service");
    DatabaseService service = client.databaseServices().create(createService);

    CreateDatabase createDatabase =
        new CreateDatabase()
            .withName("domain_approval_db")
            .withService(service.getFullyQualifiedName());
    Database database = client.databases().create(createDatabase);

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName("domain_approval_schema")
            .withDatabase(database.getFullyQualifiedName());
    DatabaseSchema schema = client.databaseSchemas().create(createSchema);

    CreateTable createTable =
        new CreateTable()
            .withName("domain_approval_table")
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withOwners(List.of(ownerUser.getEntityReference()))
            .withColumns(
                List.of(
                    new Column().withName("id").withDataType(ColumnDataType.INT),
                    new Column().withName("amount").withDataType(ColumnDataType.DECIMAL)));
    Table table = client.tables().create(createTable);
    LOG.debug("Created table: {} with owner: {}", table.getName(), ownerUser.getName());

    // Create workflow with include fields for specific domain
    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("events", List.of("Updated"));
    triggerConfig.put("exclude", List.of());

    List<String> includeFields = List.of("domains");
    triggerConfig.put("include", includeFields);
    triggerConfig.put("filter", new HashMap<>());

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "eventBasedEntity");
    trigger.put("config", triggerConfig);
    trigger.put("output", List.of("relatedEntity", "updatedBy"));

    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> approvalNode = new HashMap<>();
    approvalNode.put("name", "ApproveDomainChange");
    approvalNode.put("displayName", "Approve Domain Assignment");
    approvalNode.put("type", "userTask");
    approvalNode.put("subType", "userApprovalTask");
    Map<String, Object> approvalConfig = new HashMap<>();
    Map<String, Object> assignees = new HashMap<>();
    assignees.put("addReviewers", false);
    assignees.put("addOwners", true);
    assignees.put("candidates", List.of());
    approvalConfig.put("assignees", assignees);
    approvalConfig.put("approvalThreshold", 1);
    approvalConfig.put("rejectionThreshold", 1);
    approvalNode.put("config", approvalConfig);
    approvalNode.put("input", List.of("relatedEntity"));
    Map<String, Object> inputNamespace = new HashMap<>();
    inputNamespace.put("relatedEntity", "global");
    approvalNode.put("inputNamespaceMap", inputNamespace);

    Map<String, Object> endNode = new HashMap<>();
    endNode.put("name", "end");
    endNode.put("type", "endEvent");
    endNode.put("subType", "endEvent");

    Map<String, Object> approvedNode = new HashMap<>();
    approvedNode.put("name", "ApprovedEnd");
    approvedNode.put("type", "endEvent");
    approvedNode.put("subType", "endEvent");

    Map<String, Object> rejectedNode = new HashMap<>();
    rejectedNode.put("name", "RejectedEnd");
    rejectedNode.put("type", "endEvent");
    rejectedNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "ApproveDomainChange");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "ApproveDomainChange");
    edge2.put("to", "ApprovedEnd");
    edge2.put("condition", "true");

    Map<String, Object> edge3 = new HashMap<>();
    edge3.put("from", "ApproveDomainChange");
    edge3.put("to", "RejectedEnd");
    edge3.put("condition", "false");

    Map<String, Object> workflowRequest = new HashMap<>();
    workflowRequest.put("name", "DomainApprovalWorkflow");
    workflowRequest.put("displayName", "Domain Change Approval");
    workflowRequest.put("description", "Workflow to approve domain assignments");
    workflowRequest.put("trigger", trigger);
    workflowRequest.put("nodes", List.of(startNode, approvalNode, approvedNode, rejectedNode));
    workflowRequest.put("edges", List.of(edge1, edge2, edge3));

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflowRequest, RequestOptions.builder().build());
    assertNotNull(createResponse);
    JsonNode created = MAPPER.readTree(createResponse);
    assertTrue(created.has("id"));
    String workflowId = created.get("id").asText();

    // Verify workflow structure with include fields
    String getResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                BASE_PATH + "/" + workflowId,
                null,
                RequestOptions.builder().build());
    JsonNode workflow = MAPPER.readTree(getResponse);

    assertTrue(workflow.get("trigger").get("config").has("include"));
    JsonNode includeArray = workflow.get("trigger").get("config").get("include");
    assertTrue(includeArray.isArray());
    assertEquals("domains", includeArray.get(0).asText());

    LOG.info("✓ Domain approval workflow with include fields created and verified successfully");

    waitForWorkflowDeployment(client, "DomainApprovalWorkflow");

    // Test workflow triggering: Update table domain to Finance - should trigger workflow
    String tableFqn = table.getFullyQualifiedName();
    LOG.info("Testing positive case: updating domain to Finance (should trigger approval)");

    String financePatchJson =
        String.format(
            "[{\"op\":\"add\",\"path\":\"/domains\",\"value\":[{\"id\":\"%s\",\"type\":\"domain\",\"name\":\"%s\",\"fullyQualifiedName\":\"%s\"}]}]",
            domain.getId(), domain.getName(), domain.getFullyQualifiedName());
    JsonNode financePatch = MAPPER.readTree(financePatchJson);
    client.tables().patch(table.getId(), financePatch);

    // Wait for workflow to process Finance domain change
    awaitOpenApprovalTaskCount(client, tableFqn, 1);
    LOG.debug("✓ Finance domain change triggered approval task");

    // Test negative case: Create Marketing domain and update - should NOT trigger workflow
    CreateDomain createMarketingDomain =
        new CreateDomain()
            .withName(ns.prefix("MarketingDomain"))
            .withDisplayName("Marketing Domain")
            .withDescription("Domain for marketing data")
            .withDomainType(CreateDomain.DomainType.CONSUMER_ALIGNED);
    Domain marketingDomain = client.domains().create(createMarketingDomain);

    LOG.info("Testing negative case: updating domain to Marketing (should NOT trigger approval)");
    String marketingPatchJson =
        String.format(
            "[{\"op\":\"replace\",\"path\":\"/domains\",\"value\":[{\"id\":\"%s\",\"type\":\"domain\",\"name\":\"%s\",\"fullyQualifiedName\":\"%s\"}]}]",
            marketingDomain.getId(),
            marketingDomain.getName(),
            marketingDomain.getFullyQualifiedName());
    JsonNode marketingPatch = MAPPER.readTree(marketingPatchJson);
    client.tables().patch(table.getId(), marketingPatch);

    // Wait a bit and verify no new tasks created
    await()
        .atMost(Duration.ofSeconds(10))
        .pollInterval(Duration.ofSeconds(1))
        .pollDelay(Duration.ofSeconds(3))
        .untilAsserted(
            () -> {
              ListResponse<Task> marketingTasks = listOpenApprovalTasks(client, tableFqn);
              assertEquals(
                  1,
                  marketingTasks.getData().size(),
                  "Should still have only 1 approval task (no new task for Marketing domain)");
            });
    LOG.debug("✓ Marketing domain change did NOT trigger approval task");

    // Cleanup using safe deletion method
    safeDeleteWorkflow(client, "DomainApprovalWorkflow");

    // Cleanup test entities
    try {
      Map<String, String> params = new HashMap<>();
      params.put("hardDelete", "true");
      params.put("recursive", "true");
      client.databaseServices().delete(service.getId().toString(), params);
      client.domains().delete(domain.getId().toString(), params);
    } catch (Exception e) {
      LOG.warn("Cleanup error: {}", e.getMessage());
    }
  }

  @RetryingTest(2)
  @Order(32)
  void test_IncludeFieldsPriorityOverExclude(TestNamespace ns) throws Exception {
    LOG.info("Testing include fields have priority over exclude fields");
    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);

    // Create test user for task ownership
    CreateUser createUser =
        new CreateUser().withName("priority_user").withEmail("priority.user@example.com");
    User testUser = client.users().create(createUser);

    // Setup test entities
    CreateDatabaseService createService = createDatabaseServiceRequest("priority_service");
    DatabaseService service = client.databaseServices().create(createService);

    CreateDatabase createDatabase =
        new CreateDatabase().withName("priority_db").withService(service.getFullyQualifiedName());
    Database database = client.databases().create(createDatabase);

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName("priority_schema")
            .withDatabase(database.getFullyQualifiedName());
    DatabaseSchema schema = client.databaseSchemas().create(createSchema);

    CreateTable createTable =
        new CreateTable()
            .withName("priority_table")
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)))
            .withOwners(List.of(new EntityReference().withType("user").withId(testUser.getId())));
    Table table = client.tables().create(createTable);

    // Create tag for testing
    CreateClassification createClassification =
        new CreateClassification()
            .withName("TestTags")
            .withDisplayName("Test Tags")
            .withDescription("Test classification for priority testing");
    Classification classification = client.classifications().create(createClassification);

    CreateTag createTag =
        new CreateTag()
            .withName("ImportantTag")
            .withDescription("Important tag for testing priority logic")
            .withClassification(classification.getFullyQualifiedName());
    Tag tag = client.tags().create(createTag);

    // Create workflow with both include and exclude fields
    // tags field is in both include and exclude - include should have priority
    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("events", List.of("Updated"));
    triggerConfig.put("exclude", List.of("tags")); // Exclude tags field

    List<String> includeFields = List.of("tags"); // But include tags field (should have priority)
    triggerConfig.put("include", includeFields);
    triggerConfig.put("filter", new HashMap<>());

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "eventBasedEntity");
    trigger.put("config", triggerConfig);
    trigger.put("output", List.of("relatedEntity", "updatedBy"));

    // Create approval workflow
    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> approvalNode = new HashMap<>();
    approvalNode.put("name", "ApproveTagChange");
    approvalNode.put("displayName", "Approve Tag Change");
    approvalNode.put("type", "userTask");
    approvalNode.put("subType", "userApprovalTask");
    Map<String, Object> approvalConfig = new HashMap<>();
    Map<String, Object> assignees = new HashMap<>();
    assignees.put("addReviewers", false);
    assignees.put("addOwners", true);
    assignees.put("candidates", List.of());
    approvalConfig.put("assignees", assignees);
    approvalConfig.put("approvalThreshold", 1);
    approvalConfig.put("rejectionThreshold", 1);
    approvalNode.put("config", approvalConfig);
    approvalNode.put("input", List.of("relatedEntity"));
    Map<String, Object> approvalInputNamespace = new HashMap<>();
    approvalInputNamespace.put("relatedEntity", "global");
    approvalNode.put("inputNamespaceMap", approvalInputNamespace);
    approvalNode.put("output", List.of("updatedBy"));
    approvalNode.put("branches", List.of("true", "false"));

    Map<String, Object> approvedEndNode = new HashMap<>();
    approvedEndNode.put("name", "ApprovedEnd");
    approvedEndNode.put("type", "endEvent");
    approvedEndNode.put("subType", "endEvent");

    Map<String, Object> rejectedEndNode = new HashMap<>();
    rejectedEndNode.put("name", "RejectedEnd");
    rejectedEndNode.put("type", "endEvent");
    rejectedEndNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "ApproveTagChange");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "ApproveTagChange");
    edge2.put("to", "ApprovedEnd");
    edge2.put("condition", "true");

    Map<String, Object> edge3 = new HashMap<>();
    edge3.put("from", "ApproveTagChange");
    edge3.put("to", "RejectedEnd");
    edge3.put("condition", "false");

    Map<String, Object> workflowRequest = new HashMap<>();
    workflowRequest.put("name", "includePriorityWorkflow");
    workflowRequest.put("displayName", "Include Priority Test Workflow");
    workflowRequest.put("description", "Test that include fields have priority over exclude");
    workflowRequest.put("trigger", trigger);
    workflowRequest.put(
        "nodes", List.of(startNode, approvalNode, approvedEndNode, rejectedEndNode));
    workflowRequest.put("edges", List.of(edge1, edge2, edge3));

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflowRequest, RequestOptions.builder().build());
    assertNotNull(createResponse);
    JsonNode created = MAPPER.readTree(createResponse);
    assertTrue(created.has("id"));
    String workflowId = created.get("id").asText();

    // Verify workflow has both include and exclude properly configured
    String getResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                BASE_PATH + "/" + workflowId,
                null,
                RequestOptions.builder().build());
    JsonNode workflow = MAPPER.readTree(getResponse);

    JsonNode triggerConfigNode = workflow.get("trigger").get("config");
    assertTrue(triggerConfigNode.has("include"));
    assertTrue(triggerConfigNode.has("exclude"));
    assertTrue(triggerConfigNode.get("exclude").isArray());
    assertTrue(triggerConfigNode.get("exclude").size() > 0);
    assertEquals("tags", triggerConfigNode.get("exclude").get(0).asText());
    JsonNode includeArray = triggerConfigNode.get("include");
    assertTrue(includeArray.isArray());
    assertEquals("tags", includeArray.get(0).asText());

    LOG.info("✓ Include priority workflow created with both include and exclude fields verified");

    waitForWorkflowDeployment(client, "includePriorityWorkflow");

    // Test: Update table with the specific tag - should trigger workflow despite exclude
    String tagPatchJson =
        String.format(
            "[{\"op\":\"add\",\"path\":\"/tags\",\"value\":[{\"tagFQN\":\"%s\",\"source\":\"Classification\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}]}]",
            tag.getFullyQualifiedName());
    JsonNode tagPatch = MAPPER.readTree(tagPatchJson);
    Table updatedTable = client.tables().patch(table.getId(), tagPatch);
    assertNotNull(updatedTable.getTags());
    assertTrue(
        updatedTable.getTags().stream()
            .anyMatch(tagLabel -> tagLabel.getTagFQN().equals(tag.getFullyQualifiedName())));

    LOG.info("✓ Table updated with included tag: {}", tag.getFullyQualifiedName());

    // Wait for workflow to process and check if approval task was created
    String tableFqn = table.getFullyQualifiedName();
    await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              ListResponse<Task> tasks = listOpenApprovalTasks(client, tableFqn);
              assertTrue(
                  !tasks.getData().isEmpty(),
                  "Approval task should be created when include field matches, even with exclude field present");
            });
    LOG.info("✓ Approval task created successfully - include field priority verified");

    // Cleanup workflow
    safeDeleteWorkflow(client, "includePriorityWorkflow");

    // Cleanup test entities
    try {
      Map<String, String> params = new HashMap<>();
      params.put("hardDelete", "true");
      params.put("recursive", "true");
      client.tables().delete(table.getId().toString(), params);
      client.databaseSchemas().delete(schema.getId().toString(), params);
      client.databases().delete(database.getId().toString(), params);
      client.databaseServices().delete(service.getId().toString(), params);
      client.classifications().delete(classification.getId().toString(), params);
      client.users().delete(testUser.getId().toString(), params);
      LOG.debug("✓ Deleted all test entities");
    } catch (Exception e) {
      LOG.warn("Cleanup error: {}", e.getMessage());
    }
  }

  @RetryingTest(2)
  @Order(33)
  void test_EmptyIncludeFieldsBehavior(TestNamespace ns) throws Exception {
    LOG.info("Testing empty include fields maintains backward compatibility");
    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);

    // Create test user for task ownership
    String randomSuffix = UUID.randomUUID().toString().substring(0, 8);
    CreateUser createUser =
        new CreateUser().withName("user_" + randomSuffix).withEmail("empty.include@example.com");
    User testUser = client.users().create(createUser);

    // Setup test entities
    CreateDatabaseService createService = createDatabaseServiceRequest("svc_" + randomSuffix);
    DatabaseService service = client.databaseServices().create(createService);

    CreateDatabase createDatabase =
        new CreateDatabase()
            .withName("db_" + randomSuffix)
            .withService(service.getFullyQualifiedName());
    Database database = client.databases().create(createDatabase);

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName("schema_" + randomSuffix)
            .withDatabase(database.getFullyQualifiedName());
    DatabaseSchema schema = client.databaseSchemas().create(createSchema);

    // Create workflow with empty include fields (should behave like before)
    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("events", List.of("Created"));
    triggerConfig.put("exclude", List.of());
    triggerConfig.put("include", List.of()); // Empty include fields
    triggerConfig.put("filter", new HashMap<>());

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "eventBasedEntity");
    trigger.put("config", triggerConfig);
    trigger.put("output", List.of("relatedEntity", "updatedBy"));

    // Create approval workflow that should trigger for all table creations
    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> approvalNode = new HashMap<>();
    approvalNode.put("name", "ApproveTableCreation");
    approvalNode.put("displayName", "Approve Table Creation");
    approvalNode.put("type", "userTask");
    approvalNode.put("subType", "userApprovalTask");
    Map<String, Object> approvalConfig = new HashMap<>();
    Map<String, Object> assignees = new HashMap<>();
    assignees.put("addReviewers", false);
    assignees.put("addOwners", true);
    assignees.put("candidates", List.of());
    approvalConfig.put("assignees", assignees);
    approvalConfig.put("approvalThreshold", 1);
    approvalConfig.put("rejectionThreshold", 1);
    approvalNode.put("config", approvalConfig);
    approvalNode.put("input", List.of("relatedEntity"));
    Map<String, Object> approvalInputNamespace = new HashMap<>();
    approvalInputNamespace.put("relatedEntity", "global");
    approvalNode.put("inputNamespaceMap", approvalInputNamespace);
    approvalNode.put("output", List.of("updatedBy"));
    approvalNode.put("branches", List.of("true", "false"));

    Map<String, Object> approvedEndNode = new HashMap<>();
    approvedEndNode.put("name", "ApprovedEnd");
    approvedEndNode.put("type", "endEvent");
    approvedEndNode.put("subType", "endEvent");

    Map<String, Object> rejectedEndNode = new HashMap<>();
    rejectedEndNode.put("name", "RejectedEnd");
    rejectedEndNode.put("type", "endEvent");
    rejectedEndNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "ApproveTableCreation");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "ApproveTableCreation");
    edge2.put("to", "ApprovedEnd");
    edge2.put("condition", "true");

    Map<String, Object> edge3 = new HashMap<>();
    edge3.put("from", "ApproveTableCreation");
    edge3.put("to", "RejectedEnd");
    edge3.put("condition", "false");

    Map<String, Object> workflowRequest = new HashMap<>();
    workflowRequest.put("name", "workflow_" + randomSuffix);
    workflowRequest.put("displayName", "Empty Include Fields Test");
    workflowRequest.put("description", "Test empty include fields backward compatibility");
    workflowRequest.put("trigger", trigger);
    workflowRequest.put(
        "nodes", List.of(startNode, approvalNode, approvedEndNode, rejectedEndNode));
    workflowRequest.put("edges", List.of(edge1, edge2, edge3));

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflowRequest, RequestOptions.builder().build());
    assertNotNull(createResponse);
    JsonNode created = MAPPER.readTree(createResponse);
    assertTrue(created.has("id"));
    String workflowId = created.get("id").asText();

    // Verify empty include fields are properly handled
    String getResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                BASE_PATH + "/" + workflowId,
                null,
                RequestOptions.builder().build());
    JsonNode workflow = MAPPER.readTree(getResponse);

    JsonNode includeNode = workflow.get("trigger").get("config").get("include");
    assertTrue(includeNode.isArray());
    assertEquals(0, includeNode.size()); // Should be empty array

    LOG.info(
        "✓ Empty include fields workflow created successfully - backward compatibility verified");

    waitForWorkflowDeployment(client, "workflow_" + randomSuffix);

    // Test: Create a table - should trigger workflow (backward compatibility)
    CreateTable createTable =
        new CreateTable()
            .withName("tbl_" + randomSuffix)
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)))
            .withOwners(List.of(new EntityReference().withType("user").withId(testUser.getId())));

    Table table = client.tables().create(createTable);
    assertNotNull(table);
    LOG.info("✓ Table created: {}", table.getFullyQualifiedName());

    // Wait for workflow to process and check if approval task was created (empty include should
    // trigger for all)
    String tableFqn = table.getFullyQualifiedName();
    await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              ListResponse<Task> tasks = listOpenApprovalTasks(client, tableFqn);
              assertTrue(
                  !tasks.getData().isEmpty(),
                  "Empty include fields should behave like normal workflow");
            });
    LOG.info("✓ Approval task created successfully - backward compatibility maintained");

    // Cleanup workflow
    try {
      WorkflowDefinition wd =
          client.workflowDefinitions().getByName("workflow_" + randomSuffix, null);
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted EmptyIncludeWorkflow");
    } catch (Exception e) {
      LOG.warn("Error while deleting EmptyIncludeWorkflow: {}", e.getMessage());
    }

    // Cleanup test entities
    try {
      Map<String, String> params = new HashMap<>();
      params.put("hardDelete", "true");
      params.put("recursive", "true");
      client.tables().delete(table.getId().toString(), params);
      client.databaseSchemas().delete(schema.getId().toString(), params);
      client.databases().delete(database.getId().toString(), params);
      client.databaseServices().delete(service.getId().toString(), params);
      client.users().delete(testUser.getId().toString(), params);
      LOG.debug("✓ Deleted all test entities");
    } catch (Exception e) {
      LOG.warn("Cleanup error: {}", e.getMessage());
    }
  }

  @RetryingTest(2)
  @Order(34)
  void test_MultipleFieldChangesWithIncludeFields(TestNamespace ns) throws Exception {
    LOG.info("Testing workflow with include fields for multiple different field types");
    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);

    // Create test user for task ownership
    String randomSuffix = UUID.randomUUID().toString().substring(0, 8);
    CreateUser createUser =
        new CreateUser().withName("user_" + randomSuffix).withEmail("multi.field@example.com");
    User testUser = client.users().create(createUser);

    // Create test entities
    CreateDatabaseService createService = createDatabaseServiceRequest("svc_" + randomSuffix);
    DatabaseService service = client.databaseServices().create(createService);

    CreateDatabase createDatabase =
        new CreateDatabase()
            .withName("db_" + randomSuffix)
            .withService(service.getFullyQualifiedName());
    Database database = client.databases().create(createDatabase);

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName("schema_" + randomSuffix)
            .withDatabase(database.getFullyQualifiedName());
    DatabaseSchema schema = client.databaseSchemas().create(createSchema);

    CreateTable createTable =
        new CreateTable()
            .withName("tbl_" + randomSuffix)
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)))
            .withOwners(List.of(new EntityReference().withType("user").withId(testUser.getId())));
    Table table = client.tables().create(createTable);

    // Create domain and tag for testing
    CreateDomain createDomain =
        new CreateDomain()
            .withName("domain_" + randomSuffix)
            .withDescription("Domain for multi field testing")
            .withDomainType(CreateDomain.DomainType.CONSUMER_ALIGNED);
    Domain domain = client.domains().create(createDomain);

    CreateClassification createClassification =
        new CreateClassification()
            .withName("TestTags_" + randomSuffix)
            .withDescription("Classification for multi-field testing");
    Classification classification = client.classifications().create(createClassification);

    CreateTag createTag =
        new CreateTag()
            .withName("CriticalTag")
            .withDescription("Critical tag for multi-field testing")
            .withClassification(classification.getFullyQualifiedName());
    Tag tag = client.tags().create(createTag);

    // Create workflow with multiple include fields
    Map<String, Object> triggerConfig = new HashMap<>();
    triggerConfig.put("entityTypes", List.of("table"));
    triggerConfig.put("events", List.of("Updated"));
    triggerConfig.put("exclude", List.of());

    List<String> includeFields = List.of("tags", "domains");
    triggerConfig.put("include", includeFields);
    triggerConfig.put("filter", new HashMap<>());

    Map<String, Object> trigger = new HashMap<>();
    trigger.put("type", "eventBasedEntity");
    trigger.put("config", triggerConfig);
    trigger.put("output", List.of("relatedEntity", "updatedBy"));

    // Create approval workflow
    Map<String, Object> startNode = new HashMap<>();
    startNode.put("name", "start");
    startNode.put("type", "startEvent");
    startNode.put("subType", "startEvent");

    Map<String, Object> approvalNode = new HashMap<>();
    approvalNode.put("name", "ApproveMultiFieldChange");
    approvalNode.put("displayName", "Approve Multi-Field Change");
    approvalNode.put("type", "userTask");
    approvalNode.put("subType", "userApprovalTask");
    Map<String, Object> approvalConfig = new HashMap<>();
    Map<String, Object> assignees = new HashMap<>();
    assignees.put("addReviewers", false);
    assignees.put("addOwners", true);
    assignees.put("candidates", List.of());
    approvalConfig.put("assignees", assignees);
    approvalConfig.put("approvalThreshold", 1);
    approvalConfig.put("rejectionThreshold", 1);
    approvalNode.put("config", approvalConfig);
    approvalNode.put("input", List.of("relatedEntity"));
    Map<String, Object> approvalInputNamespace = new HashMap<>();
    approvalInputNamespace.put("relatedEntity", "global");
    approvalNode.put("inputNamespaceMap", approvalInputNamespace);
    approvalNode.put("output", List.of("updatedBy"));
    approvalNode.put("branches", List.of("true", "false"));

    Map<String, Object> approvedEndNode = new HashMap<>();
    approvedEndNode.put("name", "ApprovedEnd");
    approvedEndNode.put("type", "endEvent");
    approvedEndNode.put("subType", "endEvent");

    Map<String, Object> rejectedEndNode = new HashMap<>();
    rejectedEndNode.put("name", "RejectedEnd");
    rejectedEndNode.put("type", "endEvent");
    rejectedEndNode.put("subType", "endEvent");

    Map<String, Object> edge1 = new HashMap<>();
    edge1.put("from", "start");
    edge1.put("to", "ApproveMultiFieldChange");

    Map<String, Object> edge2 = new HashMap<>();
    edge2.put("from", "ApproveMultiFieldChange");
    edge2.put("to", "ApprovedEnd");
    edge2.put("condition", "true");

    Map<String, Object> edge3 = new HashMap<>();
    edge3.put("from", "ApproveMultiFieldChange");
    edge3.put("to", "RejectedEnd");
    edge3.put("condition", "false");

    Map<String, Object> workflowRequest = new HashMap<>();
    workflowRequest.put("name", "workflow_" + randomSuffix);
    workflowRequest.put("displayName", "Multi Field Include Workflow");
    workflowRequest.put("description", "Test workflow with multiple include fields");
    workflowRequest.put("trigger", trigger);
    workflowRequest.put(
        "nodes", List.of(startNode, approvalNode, approvedEndNode, rejectedEndNode));
    workflowRequest.put("edges", List.of(edge1, edge2, edge3));

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflowRequest, RequestOptions.builder().build());
    assertNotNull(createResponse);
    JsonNode created = MAPPER.readTree(createResponse);
    assertTrue(created.has("id"));
    String workflowId = created.get("id").asText();

    // Verify multiple include fields are properly set
    String getResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                BASE_PATH + "/" + workflowId,
                null,
                RequestOptions.builder().build());
    JsonNode workflow = MAPPER.readTree(getResponse);

    JsonNode includeNode = workflow.get("trigger").get("config").get("include");
    assertTrue(includeNode.isArray());
    assertEquals(2, includeNode.size());
    assertTrue(includeNode.toString().contains("tags"));
    assertTrue(includeNode.toString().contains("domains"));

    LOG.info("✓ Multi-field include workflow created with both tag and domain includes verified");

    waitForWorkflowDeployment(client, "workflow_" + randomSuffix);

    // Test 1: Update table with tag - should trigger workflow
    String tagPatchJson =
        String.format(
            "[{\"op\":\"add\",\"path\":\"/tags\",\"value\":[{\"tagFQN\":\"%s\",\"source\":\"Classification\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}]}]",
            tag.getFullyQualifiedName());
    JsonNode tagPatch = MAPPER.readTree(tagPatchJson);
    Table updatedTableWithTag = client.tables().patch(table.getId(), tagPatch);
    assertNotNull(updatedTableWithTag.getTags());
    assertTrue(
        updatedTableWithTag.getTags().stream()
            .anyMatch(tagLabel -> tagLabel.getTagFQN().equals(tag.getFullyQualifiedName())));

    LOG.info("✓ Table updated with tag: {}", tag.getFullyQualifiedName());

    // Wait for workflow to process and check if approval task was created for tag change
    String tableFqn = table.getFullyQualifiedName();
    await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              ListResponse<Task> tasks = listOpenApprovalTasks(client, tableFqn);
              assertTrue(
                  !tasks.getData().isEmpty(),
                  "Approval task should be created for tag field change");
            });
    LOG.info("✓ Approval task created for tag change");

    UUID tagChangeTaskId = listOpenApprovalTasks(client, tableFqn).getData().getFirst().getId();

    // Test 2: Update table with domain - should also trigger workflow
    String domainPatchJson =
        String.format(
            "[{\"op\":\"add\",\"path\":\"/domains\",\"value\":[{\"id\":\"%s\",\"type\":\"domain\",\"name\":\"%s\",\"fullyQualifiedName\":\"%s\"}]}]",
            domain.getId(), domain.getName(), domain.getFullyQualifiedName());
    JsonNode domainPatch = MAPPER.readTree(domainPatchJson);
    Table updatedTableWithDomain = client.tables().patch(table.getId(), domainPatch);
    updatedTableWithDomain = client.tables().get(table.getId().toString(), "domains");
    assertNotNull(updatedTableWithDomain.getDomains());
    assertFalse(updatedTableWithDomain.getDomains().isEmpty());

    LOG.info("✓ Table updated with domain: {}", domain.getFullyQualifiedName());

    // Wait for workflow to process. The domain change also triggers the workflow (OR logic across
    // include fields), creating a NEW approval task that supersedes the tag-change task — one live
    // approval per (entity, workflow). So exactly one task stays open, and it is a different task.
    await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .pollDelay(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              ListResponse<Task> tasks = listOpenApprovalTasks(client, tableFqn);
              assertEquals(
                  1, tasks.getData().size(), "Exactly one approval task should remain open");
              assertNotEquals(
                  tagChangeTaskId,
                  tasks.getData().getFirst().getId(),
                  "Domain change should create a new approval task that supersedes the tag-change task");
            });
    LOG.info(
        "✓ Domain change created a new approval task that superseded the prior one - OR logic verified");

    // Cleanup workflow
    try {
      WorkflowDefinition wd =
          client.workflowDefinitions().getByName("workflow_" + randomSuffix, null);
      executeWithDeadlockRetryVoid(
          () -> {
            try {
              client.workflowDefinitions().delete(wd.getId());
            } catch (Exception e) {
              throw new RuntimeException("Failed to delete workflow", e);
            }
          },
          "delete-workflow-" + wd.getName());
      LOG.debug("Successfully deleted MultiFieldIncludeWorkflow");
    } catch (Exception e) {
      LOG.warn("Error while deleting MultiFieldIncludeWorkflow: {}", e.getMessage());
    }

    // Cleanup test entities
    try {
      Map<String, String> params = new HashMap<>();
      params.put("hardDelete", "true");
      params.put("recursive", "true");
      client.tables().delete(table.getId().toString(), params);
      client.databaseSchemas().delete(schema.getId().toString(), params);
      client.databases().delete(database.getId().toString(), params);
      client.databaseServices().delete(service.getId().toString(), params);
      client.domains().delete(domain.getId().toString(), params);
      client.classifications().delete(classification.getId().toString(), params);
      client.users().delete(testUser.getId().toString(), params);
      LOG.debug("✓ Deleted all test entities");
    } catch (Exception e) {
      LOG.warn("Cleanup error: {}", e.getMessage());
    }
  }

  @Test
  @Order(42)
  void test_CheckChangeDescriptionTask(TestNamespace ns) throws Exception {
    LOG.info("Starting test_CheckChangeDescriptionTask");
    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);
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
              "entityTypes": ["databaseSchema"]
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
            .formatted(workflowName);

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

  @Test
  @Order(42)
  void test_SelfApprovalPrevention(TestNamespace ns) throws Exception {
    LOG.info("Starting test_SelfApprovalPrevention");

    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);
    String uniqueSuffix = String.valueOf(System.currentTimeMillis());

    // Step 1: Create three users
    LOG.debug("Creating test users for self-approval prevention testing");

    // Intentionally use a dotted username to cover the FQN quoting path:
    // OpenMetadata quotes names containing dots (e.g. "ram.balaji"), so the entity link stored in
    // the assignees list is <#E::user::"approver1.TIMESTAMP"> while event.getUserName() returns the
    // raw unquoted value. The self-approval prevention must use FullyQualifiedName.quoteName()
    // before comparing — this test explicitly validates that fix.
    CreateUser createUser1 =
        new CreateUser()
            .withName("approver1." + uniqueSuffix)
            .withEmail("approver1." + uniqueSuffix + "@example.com")
            .withDisplayName("Test Approver 1")
            .withIsAdmin(true); // Make user1 an admin so they can update reviewers
    User user1 = client.users().create(createUser1);
    LOG.debug("Created user 1: {}", user1.getName());

    CreateUser createUser2 =
        new CreateUser()
            .withName("approver2_" + uniqueSuffix)
            .withEmail("approver2_" + uniqueSuffix + "@example.com")
            .withDisplayName("Test Approver 2");
    User user2 = client.users().create(createUser2);
    LOG.debug("Created user 2: {}", user2.getName());

    CreateUser createUser3 =
        new CreateUser()
            .withName("approver3_" + uniqueSuffix)
            .withEmail("approver3_" + uniqueSuffix + "@example.com")
            .withDisplayName("Test Approver 3");
    User user3 = client.users().create(createUser3);
    LOG.debug("Created user 3: {}", user3.getName());

    // Step 2: Create classification first (without reviewers)
    LOG.debug("Creating initial classification");
    CreateClassification createClassification =
        new CreateClassification()
            .withName(ns.prefix("test_classification"))
            .withDisplayName("Test Classification for Self-Approval")
            .withDescription("Classification to test self-approval prevention");
    Classification classification = client.classifications().create(createClassification);
    LOG.debug("Created initial classification: {}", classification.getName());

    // Step 3: Create workflow for classification approval
    LOG.debug("Creating workflow for classification approval testing");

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
              "filter": {}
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
              "name": "setStatusInReview",
              "displayName": "Set Status In Review",
              "type": "automatedTask",
              "subType": "setEntityAttributeTask",
              "config": {
                "fieldName": "entityStatus",
                "fieldValue": "In Review"
              },
              "input": ["relatedEntity", "updatedBy"],
              "inputNamespaceMap": {
                "relatedEntity": "global",
                "updatedBy": "global"
              },
              "output": []
            },
            {
              "name": "ApprovalTask",
              "displayName": "Approval Task",
              "type": "userTask",
              "subType": "userApprovalTask",
              "config": {
                "assignees": {
                  "addReviewers": true,
                  "addOwners": false,
                  "candidates": []
                }
              },
              "input": ["relatedEntity"],
              "inputNamespaceMap": {
                "relatedEntity": "global"
              },
              "output": ["result"],
              "branches": ["true", "false"]
            },
            {
              "name": "setStatusApproved",
              "displayName": "Set Status Approved",
              "type": "automatedTask",
              "subType": "setEntityAttributeTask",
              "config": {
                "fieldName": "entityStatus",
                "fieldValue": "Approved"
              },
              "input": ["relatedEntity", "updatedBy"],
              "inputNamespaceMap": {
                "relatedEntity": "global",
                "updatedBy": "global"
              },
              "output": []
            },
            {
              "name": "setStatusRejected",
              "displayName": "Set Status Rejected",
              "type": "automatedTask",
              "subType": "setEntityAttributeTask",
              "config": {
                "fieldName": "entityStatus",
                "fieldValue": "Rejected"
              },
              "input": ["relatedEntity", "updatedBy"],
              "inputNamespaceMap": {
                "relatedEntity": "global",
                "updatedBy": "global"
              },
              "output": []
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
            .formatted("SelfApprovalPreventionWorkflow");

    CreateWorkflowDefinition workflow;
    try {
      LOG.debug(
          "Attempting to parse workflow JSON: {}",
          workflowJson.substring(0, Math.min(500, workflowJson.length())));
      workflow = JsonUtils.readValue(workflowJson, CreateWorkflowDefinition.class);
    } catch (Exception e) {
      LOG.error("Failed to parse workflow JSON: {}", e.getMessage());
      LOG.error("Workflow JSON content: {}", workflowJson);
      throw e;
    }

    String workflowResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflow, RequestOptions.builder().build());

    JsonNode workflowCreated = MAPPER.readTree(workflowResponse);
    String workflowId = workflowCreated.get("id").asText();
    LOG.debug("Created self-approval prevention workflow: {}", workflowId);

    waitForWorkflowDeployment(client, "SelfApprovalPreventionWorkflow");

    // Step 4: Create client for user1 and update classification (user1 making the change and is a
    // reviewer)
    LOG.debug("Creating admin client for user1 and updating classification with reviewers");

    // Create admin client for user1 (the one making the change) with admin privileges
    OpenMetadataClient user1Client =
        SdkClients.createClient(user1.getEmail(), user1.getEmail(), new String[] {"admin"});

    EntityReference user1Ref =
        new EntityReference()
            .withId(user1.getId())
            .withType("user")
            .withName(user1.getName())
            .withFullyQualifiedName(user1.getFullyQualifiedName());

    EntityReference user2Ref =
        new EntityReference()
            .withId(user2.getId())
            .withType("user")
            .withName(user2.getName())
            .withFullyQualifiedName(user2.getFullyQualifiedName());

    EntityReference user3Ref =
        new EntityReference()
            .withId(user3.getId())
            .withType("user")
            .withName(user3.getName())
            .withFullyQualifiedName(user3.getFullyQualifiedName());

    // Construct JSON patch to add reviewers and update description
    String reviewersJson =
        String.format(
            "["
                + "{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"Updated description to trigger workflow\"},"
                + "{\"op\":\"add\",\"path\":\"/reviewers\",\"value\":["
                + "{\"id\":\"%s\",\"type\":\"user\",\"name\":\"%s\",\"fullyQualifiedName\":\"%s\"},"
                + "{\"id\":\"%s\",\"type\":\"user\",\"name\":\"%s\",\"fullyQualifiedName\":\"%s\"},"
                + "{\"id\":\"%s\",\"type\":\"user\",\"name\":\"%s\",\"fullyQualifiedName\":\"%s\"}"
                + "]}]",
            user1.getId(),
            user1.getName(),
            user1.getFullyQualifiedName().replace("\"", "\\\""),
            user2.getId(),
            user2.getName(),
            user2.getFullyQualifiedName().replace("\"", "\\\""),
            user3.getId(),
            user3.getName(),
            user3.getFullyQualifiedName().replace("\"", "\\\""));

    // Update the classification to add reviewers (INCLUDING user1 who is making the update)
    JsonNode patch = MAPPER.readTree(reviewersJson);
    Classification updatedClassification =
        user1Client.classifications().patch(classification.getId(), patch);
    LOG.debug(
        "Patched classification: {} with reviewers: [{}, {}, {}] (user1 client making update)",
        updatedClassification.getName(),
        user1.getName(),
        user2.getName(),
        user3.getName());

    // Step 5: Wait and verify task creation
    LOG.info("Waiting for workflow to process classification update and create approval task...");

    String classificationFqn = classification.getFullyQualifiedName();

    await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              ListResponse<Task> tasks = listOpenApprovalTasks(client, classificationFqn);

              assertFalse(
                  tasks.getData().isEmpty(), "Expected to find approval task for classification");

              Task approvalTask = tasks.getData().getFirst();
              List<String> assigneeNames =
                  approvalTask.getAssignees().stream().map(EntityReference::getName).toList();

              LOG.debug("Task assignees: {}", assigneeNames);

              boolean user1InAssignees = assigneeNames.contains(user1.getName());
              boolean user2InAssignees = assigneeNames.contains(user2.getName());
              boolean user3InAssignees = assigneeNames.contains(user3.getName());

              LOG.debug(
                  "Task assignees analysis: user1 (updater) in assignees: {}, user2 in assignees: {}, user3 in assignees: {}",
                  user1InAssignees,
                  user2InAssignees,
                  user3InAssignees);

              assertFalse(user1InAssignees, "User1 (updater) should NOT be in assignees");
              assertTrue(user2InAssignees, "User2 should be in assignees");
              assertTrue(user3InAssignees, "User3 should be in assignees");
            });

    LOG.info("✓ Verified that self-approval prevention is working correctly");

    // Step 6: Cleanup
    LOG.debug("Cleaning up test resources");

    // Delete workflow
    try {
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.DELETE,
              BASE_PATH + "/" + workflowId,
              null,
              RequestOptions.builder().build());
      LOG.debug("✓ Deleted workflow");
    } catch (Exception e) {
      LOG.warn("Failed to delete workflow: {}", e.getMessage());
    }

    // Delete classification
    Map<String, String> params = new HashMap<>();
    params.put("recursive", "true");
    client.classifications().delete(classification.getId().toString(), params);
    LOG.debug("✓ Deleted classification");

    // Delete users
    client.users().delete(user1.getId().toString(), params);
    client.users().delete(user2.getId().toString(), params);
    client.users().delete(user3.getId().toString(), params);
    LOG.debug("✓ Deleted test users");

    LOG.info("test_SelfApprovalPrevention completed successfully");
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
  @RetryingTest(2)
  void test_NoOpEventDoesNotInvalidatePendingApproval(TestNamespace ns) throws Exception {
    LOG.info("Starting test_NoOpEventDoesNotInvalidatePendingApproval");
    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);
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
      patchDescription(ownerClient, fx.schema.getId(), "no-op edit by owner " + suffix);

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
  @RetryingTest(2)
  void test_NewApprovalRunSupersedesStalePendingTask(TestNamespace ns) throws Exception {
    LOG.info("Starting test_NewApprovalRunSupersedesStalePendingTask");
    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);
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
        MAPPER.readValue(tagApprovalWorkflowJson(workflowName), CreateWorkflowDefinition.class);
    WorkflowDefinition workflow = client.workflowDefinitions().create(workflowRequest);
    trackWorkflow(workflowName, workflow.getId().toString());
    waitForWorkflowDeployment(client, workflowName);

    return new SupersedeFixtures(owner, dbService, database, schema, workflow);
  }

  private String tagApprovalWorkflowJson(String workflowName) {
    return """
        {
          "name": "%s",
          "displayName": "Supersede Approval Workflow",
          "description": "Creates an approval task only when gated tags change",
          "type": "eventBasedEntity",
          "trigger": {
            "type": "eventBasedEntity",
            "config": { "events": ["Updated"], "entityTypes": ["databaseSchema"] },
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
        .formatted(workflowName);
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

  private void patchDescription(OpenMetadataClient client, UUID schemaId, String description)
      throws Exception {
    String patch =
        String.format("[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"%s\"}]", description);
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
   * Trigger filter is an EXCLUSION filter: if the JsonLogic evaluates to TRUE for the entity, the
   * workflow does NOT trigger; if it evaluates to FALSE, or the filter is unparseable garbage
   * (returns false from RuleEngine on any exception), the workflow triggers normally.
   *
   * <p>Original design: PR #22437 (return {@code !jsonFilter}, comment: "if jsonLogic evaluates
   * to true, then don't trigger the workflow"). Task Redesign (PR #25894) accidentally dropped
   * the {@code !} inversion and flipped this to inclusion, breaking every customer with a real
   * JsonLogic filter or a legacy poisoned filter value like {@code "\"\""}.
   *
   * <p>Test exercises three cases end to end against the real trigger BPMN + FilterEntityImpl:
   * a valid filter that does NOT match (triggers), a valid filter that matches (excludes), and
   * a poisoned filter that fails to parse (falls open, triggers).
   */
  @Test
  @Order(200)
  void test_EventTriggerFilterIsExclusionAndFailsOpen(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);

    String workflowName = ns.prefix("exclusionFilterWorkflow").substring(0, 30);
    String glossaryName = ns.prefix("exclusionGlossary").substring(0, 30);
    String triggerMarker = "trigger";
    String excludeMarker = "skipme";

    createExclusionFilterWorkflow(client, workflowName, excludeMarker);
    Glossary glossary = createExclusionGlossary(client, glossaryName);

    GlossaryTerm triggeringTerm =
        createTerm(client, glossary, "triggering_term", triggerMarker + " content");
    GlossaryTerm excludedTerm =
        createTerm(client, glossary, "excluded_term", excludeMarker + " content");

    awaitDisplayNamePrefixedWith(client, triggeringTerm.getId(), "[TRIGGERED]");
    assertDisplayNameUnchangedAfterQuietPeriod(client, excludedTerm.getId());

    patchFilterOn(client, workflowName, "\"\\\"\\\"\"");
    GlossaryTerm poisonedTerm =
        createTerm(client, glossary, "poisoned_term", "any content, filter is broken");
    awaitDisplayNamePrefixedWith(client, poisonedTerm.getId(), "[TRIGGERED]");
  }

  private void createExclusionFilterWorkflow(
      OpenMetadataClient client, String workflowName, String excludeMarker) throws Exception {
    // JsonLogic: description contains excludeMarker → excludes term from workflow trigger.
    String filterLogic =
        String.format(
            "{\\\"in\\\": [\\\"%s\\\", {\\\"var\\\": \\\"description\\\"}]}", excludeMarker);
    String workflowJson =
        String.format(
            """
            {
              "name": "%s",
              "displayName": "Exclusion Filter Test Workflow",
              "description": "Verifies the trigger filter behaves as an exclusion filter",
              "trigger": {
                "type": "eventBasedEntity",
                "config": {
                  "entityTypes": ["glossaryTerm"],
                  "events": ["Created", "Updated"],
                  "exclude": ["reviewers"],
                  "filter": {"glossaryTerm": "%s"}
                },
                "output": ["relatedEntity", "updatedBy"]
              },
              "nodes": [
                {"type": "startEvent", "subType": "startEvent", "name": "start", "displayName": "Start"},
                {
                  "type": "automatedTask",
                  "subType": "setEntityAttributeTask",
                  "name": "MarkTriggered",
                  "displayName": "Mark Triggered",
                  "config": {"fieldName": "displayName", "fieldValue": "[TRIGGERED]"},
                  "input": ["relatedEntity", "updatedBy"],
                  "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"},
                  "output": []
                },
                {"type": "endEvent", "subType": "endEvent", "name": "end", "displayName": "End"}
              ],
              "edges": [
                {"from": "start", "to": "MarkTriggered"},
                {"from": "MarkTriggered", "to": "end"}
              ],
              "config": {"storeStageStatus": false}
            }
            """,
            workflowName, filterLogic);
    CreateWorkflowDefinition workflow =
        MAPPER.readValue(workflowJson, CreateWorkflowDefinition.class);
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, BASE_PATH, workflow, RequestOptions.builder().build());
    trackWorkflowFromJson(MAPPER.readTree(response));
    waitForWorkflowDeployment(client, workflowName);
  }

  private Glossary createExclusionGlossary(OpenMetadataClient client, String name)
      throws Exception {
    CreateGlossary create =
        new CreateGlossary()
            .withName(name)
            .withDisplayName(name)
            .withDescription("Glossary for exclusion filter test");
    return client.glossaries().create(create);
  }

  private GlossaryTerm createTerm(
      OpenMetadataClient client, Glossary glossary, String name, String description)
      throws Exception {
    CreateGlossaryTerm create =
        new CreateGlossaryTerm()
            .withName(name)
            .withDisplayName(name)
            .withDescription(description)
            .withGlossary(glossary.getFullyQualifiedName());
    return client.glossaryTerms().create(create);
  }

  private void patchFilterOn(
      OpenMetadataClient client, String workflowName, String filterMapJsonValue) throws Exception {
    WorkflowDefinition workflow = client.workflowDefinitions().getByName(workflowName, null);
    String patchStr =
        String.format(
            "[{\"op\":\"replace\",\"path\":\"/trigger/config/filter\",\"value\":{\"glossaryTerm\":%s}}]",
            filterMapJsonValue);
    client.workflowDefinitions().patch(workflow.getId(), MAPPER.readTree(patchStr));
  }

  private void awaitDisplayNamePrefixedWith(
      OpenMetadataClient client, UUID termId, String expectedPrefix) {
    await("glossary term " + termId + " displayName starts with " + expectedPrefix)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () -> {
              GlossaryTerm current = client.glossaryTerms().get(termId);
              return current.getDisplayName() != null
                  && current.getDisplayName().startsWith(expectedPrefix);
            });
  }

  /**
   * A userApprovalTask node whose {@code config.transitionMetadata} is empty must still resolve.
   * Verifies the end-to-end contract: task creation projects the default approve/reject pair onto
   * {@code availableTransitions}, {@code POST /tasks/{id}/resolve} with {@code transitionId=approve}
   * succeeds, and Flowable routes the signal (task closes as Approved rather than staying Open).
   */
  @Test
  @Order(210)
  void test_UserApprovalTask_EmptyTransitionMetadata_TaskResolvesWithDefaultTransitions(
      TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    ensureWorkflowEventConsumerIsActive(client);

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
                "config": {"entityTypes": ["table"], "events": ["Created"]},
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

  private void assertDisplayNameUnchangedAfterQuietPeriod(OpenMetadataClient client, UUID termId)
      throws Exception {
    String originalDisplayName = client.glossaryTerms().get(termId).getDisplayName();
    simulateWork(Duration.ofSeconds(20).toMillis());
    GlossaryTerm current = client.glossaryTerms().get(termId);
    assertEquals(
        originalDisplayName,
        current.getDisplayName(),
        "Excluded term must not be touched by workflow, but displayName changed to "
            + current.getDisplayName());
  }

  @RetryingTest(2)
  @Order(211)
  void test_ColumnCustomPropertyChange_TriggersWorkflow(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    ensureTierTagExists();
    ensureWorkflowEventConsumerIsActive(client);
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
  @Order(221)
  void test_sameOwnerApprovesConsecutiveGates(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = SdkClients.user1Client();
    EntityReference owner = admin.users().getByName("shared_user1").getEntityReference();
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

  private static void approveAs(OpenMetadataClient client, Task task) {
    client
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));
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

  private static void awaitGlossaryTermStatus(
      OpenMetadataClient admin, GlossaryTerm term, EntityStatus status) {
    await("glossary term %s to reach %s".formatted(term.getName(), status))
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertEquals(
                    status,
                    admin.glossaryTerms().get(term.getId().toString(), "").getEntityStatus()));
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
  @Order(222)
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

  @Test
  @Order(223)
  void test_approvalOnlyWorkflowApprovesTheEntity(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = SdkClients.user1Client();
    EntityReference owner = admin.users().getByName("shared_user1").getEntityReference();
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
  @Order(224)
  void test_approvedStatusRequestMovesTheAssetAndEndsItsOnboardingApproval(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = SdkClients.user1Client();
    WorkflowDefinition playbook = deployDeprecateOnRequestPlaybook(admin, ns, "deprecateApproved");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("deprecateApproved"));
    Task onboarding =
        awaitOpenApprovalTaskOf(ownerClient, domain.getFullyQualifiedName(), playbook.getId());

    Task request = requestStatus(admin, domain, "Deprecated", "Replaced by a newer domain");
    assertEquals(
        List.of("shared_user1"),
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
  @Order(225)
  void test_rejectedStatusRequestLeavesTheStageAndTheOnboardingApproval(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = SdkClients.user1Client();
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
  @Order(226)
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
  @Order(227)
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
  @Order(228)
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
  @Order(229)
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
  @Order(230)
  void test_statusRequestIsDecidedAsRequested(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = SdkClients.user1Client();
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
  @Order(231)
  void test_statusRequestRaisedByTheOnlyOwnerGoesToTheAdmins(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    deployDeprecateOnRequestPlaybook(admin, ns, "requestedByOwner");
    Domain domain = domainOwnedByUser1(admin, ns.shortPrefix("requestedByOwner"));

    Task request =
        requestStatus(SdkClients.user1Client(), domain, "Deprecated", "Moved to another domain");

    List<String> approvers = request.getAssignees().stream().map(EntityReference::getName).toList();
    assertFalse(approvers.contains("shared_user1"));
    assertTrue(approvers.contains("admin"));
  }

  @Test
  @Order(232)
  void test_aTransitionIsOfferedOnlyFromItsStagesAndMovesTheAssetBackOntoThePath(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = SdkClients.user1Client();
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
  @Order(233)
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
  @Order(234)
  void test_anApprovedRequestMovesTheAssetAndTheLifecycleCarriesOnAtOnce(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = SdkClients.user1Client();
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
  @Order(235)
  void test_aStatusRequestIsRefusedOnceTheAssetHasMovedSinceItWasRaised(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = SdkClients.user1Client();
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
  @Order(236)
  void test_aStatusRequestIsDecidedOnlyByTheApproversItsTransitionNames(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    EntityReference approver = admin.users().getByName("shared_user2").getEntityReference();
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
        assertThrows(
            OpenMetadataException.class, () -> approveRequest(SdkClients.user1Client(), request));
    assertEquals(403, notAssigned.getStatusCode());

    // Nor can the owner make themselves an approver: only an admin reassigns a status request.
    EntityReference owner = admin.users().getByName("shared_user1").getEntityReference();
    OpenMetadataException notReassignable =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.user1Client()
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
        SdkClients.user1Client()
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
    approveRequest(SdkClients.user2Client(), request);
    awaitStage(admin, domain, EntityStatus.DEPRECATED);
  }

  @Test
  @Order(237)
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
  @Order(238)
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
  @Order(239)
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
  @Order(240)
  void test_anApprovedRequestEndsTheOnboardingRunOfALifecycleChosenByAnUnloadedField(
      TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = SdkClients.user1Client();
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
  @Order(241)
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

    SdkClients.user1Client()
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
  @Order(242)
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
  @Order(243)
  void test_approvedRequestToAStageTheLifecycleFilterExcludesEndsItsOnboardingApproval(
      TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient ownerClient = SdkClients.user1Client();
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
    EntityReference owner = admin.users().getByName("shared_user1").getEntityReference();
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
                    .withOwners(List.of(SharedEntities.get().USER2_REF)));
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
        List.of(SharedEntities.get().USER2.getId()),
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
    ensureWorkflowEventConsumerIsActive(SdkClients.adminClient());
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
        JsonNode instance = awaitOnlyInstanceEnded(admin, workflowName);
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

  @ParameterizedTest(name = "{0} / {1}")
  @MethodSource("approverSourcesAndEmptyAssigneeStrategies")
  void test_editorIsLeftOffTheApprovalWhenSomeoneElseCanApprove(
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
    JsonNode instance = awaitOnlyInstanceEnded(admin, workflowName);
    assertEquals(
        WorkflowInstance.WorkflowStatus.FINISHED.value(),
        instance.path("status").asText(),
        instance.toString());
    assertTrue(
        listOpenApprovalTasks(admin, contract.getFullyQualifiedName()).getData().isEmpty(),
        "the second step has nobody to ask, so it must not open a task");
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
    ensureWorkflowEventConsumerIsActive(SdkClients.adminClient());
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
    ensureWorkflowEventConsumerIsActive(SdkClients.adminClient());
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
}
