package org.openmetadata.it.tests;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.SearchDocs.tagFqns;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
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
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.ProcessInstance;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.OwnedUser;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.changeRequest.ChangeDecision;
import org.openmetadata.schema.governance.changeRequest.ChangeDecisionType;
import org.openmetadata.schema.governance.workflows.ApprovalOutcome;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.services.connections.database.PostgresConnection;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared fixture of the workflow definition integration tests and of the change request tests that
 * deploy their own gates: the workflows a test creates are tracked and hard deleted after it, and
 * the helpers deploy, trigger and inspect workflow runs and the change requests they hold.
 */
@ExtendWith(TestNamespaceExtension.class)
abstract class BaseWorkflowDefinitionIT {

  static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  static final String BASE_PATH = "/v1/governance/workflowDefinitions";

  static final Logger LOG = LoggerFactory.getLogger(BaseWorkflowDefinitionIT.class);

  // Retry configuration for handling MySQL deadlocks
  static final RetryConfig DEADLOCK_RETRY_CONFIG =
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

  static final RetryRegistry RETRY_REGISTRY = RetryRegistry.of(DEADLOCK_RETRY_CONFIG);

  // Track workflows created in each test for targeted cleanup
  final ConcurrentHashMap<String, String> createdWorkflows = new ConcurrentHashMap<>();

  // The test's own users, created on first use in its namespace. USER1 can do everything through
  // a role of its own; USER2 and USER3 have no role.
  private TestNamespace userNamespace;
  private OwnedUser user1;
  private OwnedUser user2;
  private OwnedUser user3;

  @BeforeEach
  void bindUserNamespace(TestNamespace ns) {
    userNamespace = ns;
  }

  synchronized OwnedUser user1() {
    if (user1 == null) {
      user1 = OwnedUser.createAllowAll(userNamespace, "user1");
    }
    return user1;
  }

  synchronized OwnedUser user2() {
    if (user2 == null) {
      user2 = OwnedUser.create(userNamespace, "user2");
    }
    return user2;
  }

  synchronized OwnedUser user3() {
    if (user3 == null) {
      user3 = OwnedUser.create(userNamespace, "user3");
    }
    return user3;
  }

  @BeforeEach
  void resetWorkflowTracking() {
    // Clear the tracking map for each test
    createdWorkflows.clear();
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
  }

  static String latestProcessDefinitionId(String workflowName) {
    return WorkflowHandler.getInstance()
        .getRepositoryService()
        .createProcessDefinitionQuery()
        .processDefinitionKey(workflowName)
        .latestVersion()
        .singleResult()
        .getId();
  }

  /**
   * An {@link #EVENT_TAG_WORKFLOW} filter only {@code tag} passes. The trigger filter excludes the
   * entities it is true for, so every other tag is excluded and no tag update of another test
   * starts the workflow.
   */
  static String filterAdmittingOnly(EntityInterface<?> tag) throws JsonProcessingException {
    return MAPPER.writeValueAsString(
        MAPPER.writeValueAsString(
            Map.of(
                "!=", List.of(Map.of("var", "fullyQualifiedName"), tag.getFullyQualifiedName()))));
  }

  JsonNode onlyWorkflowInstance(OpenMetadataClient client, String workflowName) throws IOException {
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

  // Helper methods for retry mechanism
  <T> T executeWithDeadlockRetry(Supplier<T> operation, String operationName) {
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

  void executeWithDeadlockRetryVoid(Runnable operation, String operationName) {
    executeWithDeadlockRetry(
        () -> {
          operation.run();
          return null;
        },
        operationName);
  }

  // Helper method to register a workflow for cleanup
  void trackWorkflow(String name, String id) {
    if (name != null && id != null) {
      createdWorkflows.put(name, id);
      LOG.debug("Tracked workflow for cleanup: {} ({})", name, id);
    }
  }

  // Helper method to register a workflow from JsonNode
  void trackWorkflowFromJson(JsonNode workflow) {
    if (workflow != null && workflow.has("name") && workflow.has("id")) {
      trackWorkflow(workflow.get("name").asText(), workflow.get("id").asText());
    }
  }

  String executeWorkflowRequest(
      OpenMetadataClient client, HttpMethod method, String path, Object body) {
    return client
        .getHttpClient()
        .executeForString(method, path, body, RequestOptions.builder().build());
  }

  /** A unique workflow name: the stem and the first eight characters of a random UUID. */
  static String periodicWorkflowName(String stem) {
    return "%s_%s".formatted(stem, UUID.randomUUID().toString().substring(0, 8));
  }

  List<Tag> createClassificationWithTags(OpenMetadataClient client, String tagStem, int tagCount) {
    return createClassificationWithTags(
        client,
        tagStem,
        Collections.nCopies(tagCount, "Tag run through a periodic batch workflow"));
  }

  /** One tag per description, each carrying its description, in a classification of their own. */
  List<Tag> createClassificationWithTags(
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
                      .withOwners(List.of(user1().ref()))));
    }
    tags.forEach(
        tag ->
            waitForEntityIndexedInSearch(client, "tag_search_index", tag.getFullyQualifiedName()));
    return tags;
  }

  void createPeriodicTagWorkflow(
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

  /** A periodic batch over the tags of one classification; {@code %s} takes nodes and edges. */
  static final String PERIODIC_TAG_WORKFLOW =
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

  static final String BLOCKING_SINK_TYPE = "webhook";

  /** The entity type a periodic batch runs over, narrowed to the children of one parent entity. */
  record BatchScope(String entityType, String parentIdField, UUID parentId) {}

  /**
   * A periodic batch over the children of one parent; takes name, scope, nodes and edges. It
   * stores no stage status, so no stage row records a node's failure for the instance.
   */
  static final String PERIODIC_BATCH_WORKFLOW =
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

  /** Runs on every updated tag the filter keeps; takes name, filter and the nodes and edges. */
  static final String EVENT_TAG_WORKFLOW =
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

  void createPeriodicWorkflow(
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

  JsonNode workflowInstances(OpenMetadataClient client, String workflowName) throws IOException {
    String instancesPath =
        "/v1/governance/workflowInstances?workflowDefinitionName=%s&startTs=0&endTs=%d&limit=100"
            .formatted(workflowName, System.currentTimeMillis());
    return MAPPER
        .readTree(executeWorkflowRequest(client, HttpMethod.GET, instancesPath, null))
        .path("data");
  }

  /**
   * Waits for the one instance the workflow started for {@code entityFqn} to leave RUNNING and
   * returns it. An event-based workflow stores an instance for every event on its entity types: one
   * its filter rejects ends at once. This ignores the instances other tests' entities start.
   */
  JsonNode awaitInstanceEndedFor(OpenMetadataClient client, String workflowName, String entityFqn) {
    String ownEntity = "::" + entityFqn + ">";
    return await("the instance of %s for %s to end".formatted(workflowName, entityFqn))
        .atMost(Duration.ofMinutes(3))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () -> {
              List<JsonNode> own = new ArrayList<>();
              workflowInstances(client, workflowName)
                  .forEach(
                      instance -> {
                        String related =
                            instance.path("variables").path("global_relatedEntity").asText();
                        if (related.endsWith(ownEntity)) {
                          own.add(instance);
                        }
                      });
              return own;
            },
            own ->
                own.size() == 1
                    && !WorkflowInstance.WorkflowStatus.RUNNING
                        .value()
                        .equals(own.get(0).path("status").asText()))
        .get(0);
  }

  /**
   * Waits for the workflow's one instance to leave RUNNING and returns it. Only for a workflow no
   * event starts; an event-based one takes {@link #awaitInstanceEndedFor}.
   */
  JsonNode awaitOnlyInstanceEnded(OpenMetadataClient client, String workflowName) {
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

  static String terminatePath(String workflowInstanceId) {
    return "/v1/governance/workflowInstances/%s/terminate".formatted(workflowInstanceId);
  }

  /** Calls terminate directly, since the SDK client does not expose a 2xx status code. */
  static HttpResponse<String> terminate(String workflowInstanceId, String reason)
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

  ProcessInstance triggerRootInstance(String workflowName) {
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

  List<String> processInstanceIdsForBusinessKey(String businessKey) {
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

  void assertNoRuntimeRowsRemain(String processInstanceId) {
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

  JsonNode workflowInstance(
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

  Map<String, Object> buildMinimalWorkflowRequest(String name) {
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

  void waitForWorkflowDeployment(OpenMetadataClient client, String workflowName) {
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

  void waitForEntityIndexedInSearch(OpenMetadataClient client, String indexName, String entityFqn) {
    await("entity '" + entityFqn + "' to appear in " + indexName)
        .atMost(Duration.ofSeconds(120))
        .pollDelay(Duration.ofSeconds(1))
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .until(() -> hasEntityInSearchIndex(client, indexName, entityFqn));
  }

  boolean hasEntityInSearchIndex(OpenMetadataClient client, String indexName, String entityFqn)
      throws IOException {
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

  long getTotalHits(JsonNode searchJson) {
    if (!searchJson.has("hits") || !searchJson.get("hits").has("total")) {
      return 0;
    }
    JsonNode total = searchJson.get("hits").get("total");
    if (total.isObject() && total.has("value")) {
      return total.get("value").asLong();
    }
    return total.asLong();
  }

  static final String DATA_PRODUCT = "dataProduct";

  static final String INPUT_PORTS = "inputPorts";

  static final String NO_APPROVAL_MARKER_RULE =
      "{\"in\":[\"no-approval\",{\"var\":\"description\"}]}";

  static final String OUTPUT_PORTS = "outputPorts";

  static final String PUBLISHED_DESCRIPTION = "published description";

  // A reviewed glossary (owners USER2 and USER3, reviewer USER1) holding Revenue > NetRevenue >
  // Recognized and Costs. NetRevenue is the term the tests move; Recognized moves with it.
  record MoveFixture(GlossaryTerm costs, GlossaryTerm moved, GlossaryTerm grandchild) {}

  // A data product takes assets of its own domain only.
  static void addAsAsset(OpenMetadataClient admin, DataProduct product, Table table) {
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

  static void addEdge(ArrayNode edges, String from, String to, String condition) {
    ObjectNode edge = edges.addObject().put("from", from).put("to", to);
    if (condition != null) {
      edge.put("condition", condition);
    }
  }

  static ChangeDecision approve(String field) {
    return new ChangeDecision().withField(field).withDecision(ChangeDecisionType.APPROVE);
  }

  void approve(Task task) {
    user1()
        .client()
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));
  }

  static void approveAs(OpenMetadataClient client, Task task) {
    client
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));
  }

  Set<UUID> assigneeIds(Task task) {
    return task.getAssignees() == null
        ? Set.of()
        : task.getAssignees().stream().map(EntityReference::getId).collect(Collectors.toSet());
  }

  static void awaitGlossaryTermStatus(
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

  // Other workflows may also open approval tasks on the same entity; select the one assigned to the
  // user the workflow under test resolves as assignee.
  Task awaitOpenApprovalTaskAssignedTo(OpenMetadataClient client, String entityFqn, UUID assigneeId)
      throws Exception {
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

  // The aboutEntity filter matches by FQN prefix, so it also lists the approval tasks of the term's
  // children; only the task about the term itself approves it.
  Task awaitOwnApprovalTask(OpenMetadataClient client, GlossaryTerm term) throws Exception {
    await("open approval task about %s".formatted(term.getFullyQualifiedName()))
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(() -> ownApprovalTask(client, term) != null);
    return ownApprovalTask(client, term);
  }

  // The approval steps the runs on this glossary recorded, in the order they were decided, once
  // there are at least {@code count} of them.
  List<ApprovalOutcome> awaitRecordedApprovals(Glossary glossary, int count) {
    return await("%d recorded approvals of %s".formatted(count, glossary.getName()))
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(() -> recordedApprovals(glossary), approvals -> approvals.size() >= count);
  }

  void awaitRequestStatus(String requestId, String status) {
    await("change request " + requestId + " " + status)
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals(status, changeRequest(requestId).get("status").asText()));
  }

  // The open review task linked to the request's active revision.
  Task awaitRequestTask(String requestId, Glossary glossary) {
    return awaitRequestTask(requestId, glossary.getFullyQualifiedName());
  }

  // The open review task of the request's active revision, on any entity.
  Task awaitRequestTask(String requestId, String entityFqn) {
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

  // The open review task of a change request once its active revision is {@code revisionNumber}.
  Task awaitReviewTaskOfRevision(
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

  void awaitTaskClosed(Glossary glossary, Task task) {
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

  static BulkOperationResult bulkAssets(OpenMetadataClient client, String path, Object body)
      throws Exception {
    return MAPPER.readValue(
        client
            .getHttpClient()
            .executeForString(HttpMethod.PUT, path, body, RequestOptions.builder().build()),
        BulkOperationResult.class);
  }

  JsonNode changeRequest(String requestId) throws Exception {
    return MAPPER.readTree(
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/changeRequests/" + requestId,
                null,
                RequestOptions.builder().build()));
  }

  JsonNode changeRequestsFor(UUID entityId) throws Exception {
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

  JsonNode changeRequestsOf(OpenMetadataClient client, UUID entityId) throws Exception {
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

  JsonNode changeRequestsOn(EntityInterface entity) throws Exception {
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

  static List<String> changedFields(ChangeDescription change) {
    return Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
        .flatMap(List::stream)
        .map(FieldChange::getName)
        .distinct()
        .sorted()
        .toList();
  }

  // The fields a change request's active revision changes, in name order.
  static List<String> changedFields(JsonNode request) {
    List<String> fields = new ArrayList<>();
    request.get("activeRevision").get("ops").forEach(op -> fields.add(op.get("field").asText()));
    return fields.stream().sorted().toList();
  }

  CreateDatabaseService createDatabaseServiceRequest(String name) {
    PostgresConnection conn =
        new PostgresConnection().withHostPort("localhost:5432").withUsername("test");

    return new CreateDatabaseService()
        .withName(name)
        .withServiceType(DatabaseServiceType.Postgres)
        .withConnection(new DatabaseConnection().withConfig(conn))
        .withDescription("Test database service for workflow testing");
  }

  // Owned by USER2 (requester) and USER3 (another editor), reviewed by USER1.
  Glossary createReviewedGlossary(TestNamespace ns, String tag) {
    return SdkClients.adminClient()
        .glossaries()
        .create(
            new CreateGlossary()
                .withName(ns.prefix(tag))
                .withDisplayName("published name")
                .withDescription(PUBLISHED_DESCRIPTION)
                .withOwners(List.of(user2().ref(), user3().ref()))
                .withReviewers(List.of(user1().ref())));
  }

  static GlossaryTerm createTerm(Glossary glossary, GlossaryTerm parent, String name) {
    return SdkClients.adminClient()
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(name)
                .withGlossary(glossary.getFullyQualifiedName())
                .withParent(parent == null ? null : parent.getFullyQualifiedName())
                .withDescription("%s definition".formatted(name)));
  }

  void createWorkflow(ObjectNode workflow, String workflowName) throws Exception {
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

  String createWorkflow(OpenMetadataClient client, String workflowName, ObjectNode workflow)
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

  // An Enforce gate on description edits of one glossary whose approval needs {@code threshold}
  // votes from its reviewers.
  void deployDescriptionGate(Glossary glossary, int threshold, boolean storeStageStatus)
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

  // An Enforce-mode workflow gating {@code include} on one entity: the filter excludes every other
  // one.
  String deployEntityGate(
      OpenMetadataClient client, String entityType, String entityFqn, List<String> include)
      throws Exception {
    return deployEntityGate(client, entityType, entityFqn, include, List.of(), null);
  }

  String deployEntityGate(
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

  // Start -> In Review -> Approve -> Approved (as the approver); the approval step publishes the
  // request on approve and discards it on reject.
  void deployStatusHookWorkflow(Glossary glossary) throws Exception {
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

  // A gate on one glossary term matched by id: a move rewrites the fully qualified name, and the
  // gate judges its filter on the proposed term.
  String deployTermGateWorkflow(GlossaryTerm term, List<String> include) throws Exception {
    return deployTermGateWorkflow(term, include, false);
  }

  String deployTermGateWorkflow(GlossaryTerm term, List<String> include, boolean partialDecisions)
      throws Exception {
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

  static String descriptionAndDisplayName(String description, String displayName) {
    return ("[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"%s\"},"
            + "{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"%s\"}]")
        .formatted(description, displayName);
  }

  String currentDescriptionOf(Glossary glossary) {
    return glossaryById(glossary).getDescription();
  }

  static String descriptionPatch(String value) {
    return "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"%s\"}]".formatted(value);
  }

  static List<String> eventTypes(JsonNode events) {
    List<String> types = new ArrayList<>();
    events.forEach(event -> types.add(event.get("eventType").asText()));
    return types;
  }

  Table gatedTable(OpenMetadataClient admin, TestNamespace ns, String name) throws Exception {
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
                    .withOwners(List.of(user2().ref(), user3().ref()))
                    .withColumns(
                        List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));
    deployEntityGate(admin, "table", table.getFullyQualifiedName(), List.of());
    return table;
  }

  Glossary glossaryById(Glossary glossary) {
    return SdkClients.adminClient().glossaries().get(glossary.getId().toString(), null);
  }

  static List<String> heldFields(JsonNode request) {
    List<String> fields = new ArrayList<>();
    request.get("activeRevision").get("ops").forEach(op -> fields.add(op.get("field").asText()));
    return fields.stream().distinct().sorted().toList();
  }

  static String hookWorkflowJson(
      String workflowName, String entityType, String entityFqn, List<String> include) {
    return hookWorkflowJson(workflowName, entityType, entityFqn, include, List.of(), null);
  }

  // The filter leaves every entity but entityFqn ungated, and also any entity extraExclusion (a
  // JsonLogic rule) matches.
  static String hookWorkflowJson(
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

  static List<String> inputPortIds(OpenMetadataClient client, DataProduct product) {
    return client.dataProducts().inputPorts(product.getId()).list().getData().stream()
        .map(port -> JsonUtils.valueToTree(port).get("id").asText())
        .toList();
  }

  ListResponse<Task> listOpenApprovalTasks(OpenMetadataClient client, String entityFqn)
      throws Exception {
    Map<String, String> filters = new HashMap<>();
    filters.put("status", TaskEntityStatus.Open.value());
    filters.put("category", TaskCategory.Approval.value());
    filters.put("aboutEntity", entityFqn);
    filters.put("fields", "assignees,about");
    return client.tasks().listWithFilters(filters);
  }

  MoveFixture moveFixture(TestNamespace ns, String tag) {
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

  /** Calls moveAsync as admin directly, since the SDK client does not expose response headers. */
  static HttpResponse<String> moveTerm(GlossaryTerm term, String parentType, EntityInterface parent)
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

  JsonNode onlyChangeRequest(OpenMetadataClient client, UUID entityId) throws Exception {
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

  Task openApprovalTaskAssignedTo(OpenMetadataClient client, String entityFqn, UUID assigneeId)
      throws Exception {
    return listOpenApprovalTasks(client, entityFqn).getData().stream()
        .filter(task -> assigneeIds(task).contains(assigneeId))
        .findFirst()
        .orElse(null);
  }

  int openTaskCount(OpenMetadataClient client, String countPath) throws Exception {
    return MAPPER
        .readTree(client.getHttpClient().executeForString(HttpMethod.GET, countPath, null))
        .path("open")
        .asInt();
  }

  // Where one change of the request's active revision stands, as the API reports it.
  String outcomeOf(String requestId, String field) throws Exception {
    String outcome = null;
    for (JsonNode op : changeRequest(requestId).path("activeRevision").path("ops")) {
      if (field.equals(op.path("field").asText())) {
        outcome = op.path("outcome").asText();
      }
    }
    return outcome;
  }

  // Where one element change of the request's active revision stands, as the API reports it.
  String outcomeOf(String requestId, String field, String key) throws Exception {
    String outcome = null;
    for (JsonNode op : changeRequest(requestId).path("activeRevision").path("ops")) {
      if (field.equals(op.path("field").asText()) && key.equals(op.path("key").asText())) {
        outcome = op.path("outcome").asText();
      }
    }
    return outcome;
  }

  static List<String> outputPortIds(OpenMetadataClient client, DataProduct product) {
    return client.dataProducts().outputPorts(product.getId()).list().getData().stream()
        .map(port -> JsonUtils.valueToTree(port).get("id").asText())
        .toList();
  }

  void override(OpenMetadataClient client, String requestId, int expectedRevision, String reason) {
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.POST,
            "/v1/changeRequests/%s/override".formatted(requestId),
            Map.of("expectedRevision", expectedRevision, "reason", reason),
            RequestOptions.builder().build());
  }

  Task ownApprovalTask(OpenMetadataClient client, GlossaryTerm term) throws Exception {
    return listOpenApprovalTasks(client, term.getFullyQualifiedName()).getData().stream()
        .filter(task -> task.getAbout() != null && term.getId().equals(task.getAbout().getId()))
        .findFirst()
        .orElse(null);
  }

  static String ownersPatch(EntityReference... owners) {
    String refs =
        Arrays.stream(owners)
            .map(owner -> "{\"id\":\"%s\",\"type\":\"user\"}".formatted(owner.getId()))
            .collect(Collectors.joining(","));
    return "[{\"op\":\"replace\",\"path\":\"/owners\",\"value\":[%s]}]".formatted(refs);
  }

  // USER2 requests; USER1 reviews, joined by USER3 when two reviewers must agree.
  Glossary partialDecisionGlossary(
      TestNamespace ns, String tag, int threshold, List<String> include) throws Exception {
    List<EntityReference> reviewers =
        threshold > 1 ? List.of(user1().ref(), user3().ref()) : List.of(user1().ref());
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix(tag))
                    .withDisplayName("published name")
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withOwners(List.of(user2().ref()))
                    .withReviewers(reviewers));
    ObjectNode workflow = partialDecisionWorkflow(glossary, threshold, include);
    createWorkflow(workflow, workflow.get("name").asText());
    return glossary;
  }

  // An Enforce-mode workflow whose approval step lets reviewers decide change by change: the step
  // publishes agreed approvals and drops agreed rejections, and stays open for the rest.
  ObjectNode partialDecisionWorkflow(Glossary glossary, int threshold, List<String> include)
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

  Glossary patchEntityAs(OpenMetadataClient client, Glossary glossary, String opsJson)
      throws Exception {
    return client.glossaries().patch(glossary.getId().toString(), JsonUtils.readTree(opsJson));
  }

  static void patchEntityDescription(
      OpenMetadataClient client, DataProduct product, String description) throws Exception {
    client
        .dataProducts()
        .patch(
            product.getId().toString(),
            MAPPER.valueToTree(
                List.of(Map.of("op", "replace", "path", "/description", "value", description))));
  }

  void patchEntityDescription(OpenMetadataClient client, UUID schemaId, String description)
      throws Exception {
    String patch =
        String.format("[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"%s\"}]", description);
    client.databaseSchemas().patch(schemaId, MAPPER.readTree(patch));
  }

  // The held edit leaves the published entity unchanged; its change request is the requester's
  // single Pending one (one active request per requester and entity).
  String pendingRequestId(Glossary published, String requestedBy) throws Exception {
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

  Table portTable(OpenMetadataClient admin, TestNamespace ns, String tag) {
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

  static BulkAssets portsOf(Table table) {
    return new BulkAssets().withAssets(List.of(table.getEntityReference()));
  }

  JsonNode preview(OpenMetadataClient client, Glossary glossary, String opsJson) throws Exception {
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

  static JsonNode proposedChanges(Task task) {
    return MAPPER.valueToTree(task.getPayload()).path("proposedChanges");
  }

  List<ApprovalOutcome> recordedApprovals(Glossary glossary) throws IOException {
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

  static ChangeDecision reject(String field) {
    return new ChangeDecision().withField(field).withDecision(ChangeDecisionType.REJECT);
  }

  JsonNode requestHistory(String requestId, String kind) throws Exception {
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

  // USER1 reviews the task's revision change by change.
  void resolveChanges(Task task, TaskResolutionType resolution, ChangeDecision... changes) {
    resolveChanges(user1().client(), task, resolution, changes);
  }

  void resolveChanges(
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

  DataProduct reviewedDataProduct(OpenMetadataClient admin, TestNamespace ns, String tag) {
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
                .withReviewers(List.of(user1().ref())));
  }

  Glossary reviewedGlossary(TestNamespace ns, String tag) throws Exception {
    Glossary glossary = createReviewedGlossary(ns, tag);
    deployEntityGate(
        SdkClients.adminClient(),
        "glossary",
        glossary.getFullyQualifiedName(),
        List.of("description"));
    return glossary;
  }

  static ObjectNode statusNode(String name, String status, String updatedByNamespace) {
    ObjectNode node = MAPPER.createObjectNode();
    node.put("type", "automatedTask").put("subType", "setEntityAttributeTask").put("name", name);
    node.putObject("config").put("fieldName", "entityStatus").put("fieldValue", status);
    node.putObject("inputNamespaceMap")
        .put("relatedEntity", "global")
        .put("updatedBy", updatedByNamespace);
    return node;
  }

  // USER2 edits; the edit is held and the pending change request id comes back in the response.
  String submit(Glossary glossary, String opsJson) throws Exception {
    return pendingRequestId(patchEntityAs(user2().client(), glossary, opsJson), user2().name());
  }

  String submitDescription(Glossary glossary, String value) throws Exception {
    return submit(glossary, descriptionPatch(value));
  }

  static Table tableTaggedWith(TestNamespace ns, GlossaryTerm term) {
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

  static String tagsPatch(String... tagFqns) {
    String labels =
        Arrays.stream(tagFqns)
            .map(
                fqn ->
                    "{\"tagFQN\":\"%s\",\"source\":\"Classification\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}"
                        .formatted(fqn))
            .collect(Collectors.joining(","));
    return "[{\"op\":\"add\",\"path\":\"/tags\",\"value\":[%s]}]".formatted(labels);
  }

  boolean taskCommentContains(Task task, String text) {
    return SdkClients.adminClient().tasks().get(task.getId().toString(), "*").getComments().stream()
        .anyMatch(comment -> comment.getMessage().contains(text));
  }

  static GlossaryTerm termById(GlossaryTerm term) {
    return SdkClients.adminClient().glossaryTerms().get(term.getId().toString(), "");
  }

  static List<String> texts(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(value -> values.add(value.asText()));
    return values;
  }

  Glossary twoFieldGatedGlossary(TestNamespace ns, String tag) throws Exception {
    Glossary glossary = createReviewedGlossary(ns, tag);
    deployEntityGate(
        SdkClients.adminClient(),
        "glossary",
        glossary.getFullyQualifiedName(),
        List.of("description", "displayName"));
    return glossary;
  }
}
