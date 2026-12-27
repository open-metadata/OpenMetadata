package org.openmetadata.it.tests;

import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.UriTestUtils.assertHttpStatusFor;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.ExecutionError;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.Effect;
import org.openmetadata.schema.entity.events.EventFilterRule;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.schema.entity.events.PrefixCondition;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.PipelineService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.PipelineExecutionTrend;
import org.openmetadata.schema.type.PipelineExecutionTrendList;
import org.openmetadata.schema.type.PipelineMetrics;
import org.openmetadata.schema.type.PipelineObservability;
import org.openmetadata.schema.type.PipelineObservabilityResponse;
import org.openmetadata.schema.type.PipelineRuntimeTrend;
import org.openmetadata.schema.type.PipelineRuntimeTrendList;
import org.openmetadata.schema.type.PipelineSummary;
import org.openmetadata.schema.type.Status;
import org.openmetadata.schema.type.StatusType;
import org.openmetadata.schema.type.TableObservabilityData;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.Task;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.matching.AlertMatching;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.PipelineRepository;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.RestUtil;

/**
 * Integration tests for Pipeline entity operations.
 *
 * <p>Extends BaseEntityIT to inherit common entity tests. Adds pipeline-specific tests for tasks,
 * schedules, and execution status.
 *
 * <p>Migrated from: org.openmetadata.service.resources.pipelines.PipelineResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class PipelineResourceIT extends BaseEntityIT<Pipeline, CreatePipeline> {
  /** Where runs lived before they moved to their own table; rows left there are never read. */
  private static final String SHARED_TABLE_PIPELINE_RUNS = "pipeline.pipelineStatus";

  private static final String CERTIFICATION_GOLD = "Certification.Gold";
  private static final String PIPELINE_METRICS_PATH = "/v1/pipelines/metrics";
  // 2100-01-01: the trend endpoints require a window, and this one covers every recorded run.
  private static final long AGGREGATE_WINDOW_END_TS = 4_102_444_800_000L;
  private static final Duration CHANGE_EVENTS_TIMEOUT = Duration.ofSeconds(30);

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

  private static final TestNamespace CLASS_NAMESPACE = new TestNamespace("PipelineResourceIT");
  private static volatile PipelineService sharedService;

  @BeforeAll
  static void createSharedService() {
    sharedService = PipelineServiceTestFactory.createAirflow(CLASS_NAMESPACE);
  }

  @AfterAll
  static void deleteSharedService() {
    sharedService = null;
    NamespaceCleanup.deleteRoots(CLASS_NAMESPACE.drainTrackedRoots());
  }

  private PipelineService resolveService(TestNamespace ns) {
    PipelineService service = sharedService;
    return service != null && ns.belongsTo(PipelineResourceIT.class)
        ? service
        : PipelineServiceTestFactory.createAirflow(ns);
  }

  // ===================================================================
  // ABSTRACT METHOD IMPLEMENTATIONS (Required by BaseEntityIT)
  // ===================================================================

  @Override
  protected CreatePipeline createMinimalRequest(TestNamespace ns) {
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline"));
    request.setService(resolveService(ns).getFullyQualifiedName());
    request.setDescription("Test pipeline created by integration test");

    return request;
  }

  @Override
  protected CreatePipeline createRequest(String name, TestNamespace ns) {
    CreatePipeline request = new CreatePipeline();
    request.setName(name);
    request.setService(resolveService(ns).getFullyQualifiedName());

    return request;
  }

  @Override
  protected Pipeline createEntity(CreatePipeline createRequest) {
    return SdkClients.adminClient().pipelines().create(createRequest);
  }

  @Override
  protected Pipeline getEntity(String id) {
    return SdkClients.adminClient().pipelines().get(id);
  }

  @Override
  protected Pipeline getEntityByName(String fqn) {
    return SdkClients.adminClient().pipelines().getByName(fqn);
  }

  @Override
  protected Pipeline patchEntity(String id, Pipeline entity) {
    return SdkClients.adminClient().pipelines().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().pipelines().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().pipelines().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    SdkClients.adminClient().pipelines().delete(id, params);
  }

  @Override
  protected String getEntityType() {
    return "pipeline";
  }

  @Override
  protected void validateCreatedEntity(Pipeline entity, CreatePipeline createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    assertNotNull(entity.getService(), "Pipeline must have a service");

    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }

    assertTrue(
        entity.getFullyQualifiedName().contains(entity.getName()),
        "FQN should contain pipeline name");
  }

  @Override
  protected ListResponse<Pipeline> listEntities(ListParams params) {
    return SdkClients.adminClient().pipelines().list(params);
  }

  @Override
  protected Pipeline getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().pipelines().get(id, fields);
  }

  @Override
  protected Pipeline getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().pipelines().getByName(fqn, fields);
  }

  @Override
  protected Pipeline getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient().pipelines().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().pipelines().getVersionList(id);
  }

  @Override
  protected Pipeline getVersion(UUID id, Double version) {
    return SdkClients.adminClient().pipelines().getVersion(id.toString(), version);
  }

  // ===================================================================
  // PIPELINE-SPECIFIC TESTS
  // ===================================================================

  @Test
  void post_pipelineWithoutRequiredFields_4xx(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Service is required field
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_no_service"));

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Creating pipeline without service should fail");
  }

  @Test
  void post_pipelineWithTasks_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    List<Task> tasks =
        Arrays.asList(
            new Task().withName("task1").withDisplayName("Task 1").withDescription("First task"),
            new Task()
                .withName("task2")
                .withDisplayName("Task 2")
                .withDescription("Second task")
                .withDownstreamTasks(List.of("task1")));

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_with_tasks"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(tasks);

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline);
    assertNotNull(pipeline.getTasks());
    assertEquals(2, pipeline.getTasks().size());
  }

  @Test
  void post_pipelineWithInvalidTaskName_4xx(TestNamespace ns) {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_invalid_task"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(List.of(new Task().withName("task>invalid")));

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Creating pipeline with invalid task name should fail");
  }

  @Test
  void post_pipelineWithEmptyTaskName_400(TestNamespace ns) {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_empty_task_name"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(List.of(new Task().withName("")));

    InvalidRequestException rejected =
        assertThrows(InvalidRequestException.class, () -> createEntity(request));
    assertEquals(400, rejected.getStatusCode());
  }

  @Test
  void post_pipelineWithSourceUrl_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_with_url"));
    request.setService(service.getFullyQualifiedName());
    request.setSourceUrl("http://localhost:8080/pipelines/my_pipeline");

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline);
    assertEquals("http://localhost:8080/pipelines/my_pipeline", pipeline.getSourceUrl());
  }

  @Test
  void post_pipelineWithSchedule_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_with_schedule"));
    request.setService(service.getFullyQualifiedName());
    request.setScheduleInterval("0 0 * * *"); // Daily at midnight

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline);
    assertEquals("0 0 * * *", pipeline.getScheduleInterval());
  }

  @Test
  void put_pipelineWithTasks_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    // Create pipeline without tasks
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_add_tasks"));
    request.setService(service.getFullyQualifiedName());

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline);

    // Add tasks via update
    List<Task> tasks =
        Arrays.asList(
            new Task().withName("task1").withDescription("Added task 1"),
            new Task().withName("task2").withDescription("Added task 2"));

    pipeline.setTasks(tasks);
    Pipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertNotNull(updated);
    assertNotNull(updated.getTasks());
    assertEquals(2, updated.getTasks().size());
  }

  @Test
  void patch_pipelineDescription_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_patch_desc"));
    request.setService(service.getFullyQualifiedName());
    request.setDescription("Initial description");

    Pipeline pipeline = createEntity(request);
    assertEquals("Initial description", pipeline.getDescription());

    // Patch description
    pipeline.setDescription("Updated description");
    Pipeline patched = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals("Updated description", patched.getDescription());
  }

  @Test
  void test_pipelineInheritsDomainFromService(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a pipeline service
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    // Create a pipeline under the service
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_inherit_domain"));
    request.setService(service.getFullyQualifiedName());

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline);
    assertNotNull(pipeline.getService());
    assertEquals(service.getFullyQualifiedName(), pipeline.getService().getFullyQualifiedName());
  }

  @Test
  void test_pipelineVersionHistory(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_version"));
    request.setService(service.getFullyQualifiedName());
    request.setDescription("Initial description");

    Pipeline pipeline = createEntity(request);
    Double initialVersion = pipeline.getVersion();

    // Update to create a new version
    pipeline.setDescription("Updated description");
    Pipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertTrue(updated.getVersion() >= initialVersion);

    // Verify version history
    EntityHistory history = getVersionHistory(pipeline.getId());
    assertNotNull(history);
    assertTrue(history.getVersions().size() >= 1);
  }

  @Test
  void test_pipelineSoftDeleteRestore(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_delete"));
    request.setService(service.getFullyQualifiedName());

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline.getId());

    // Soft delete
    deleteEntity(pipeline.getId().toString());

    // Should be able to get with include deleted
    Pipeline deleted = getEntityIncludeDeleted(pipeline.getId().toString());
    assertNotNull(deleted);
    assertTrue(deleted.getDeleted());

    // Restore
    restoreEntity(pipeline.getId().toString());
    Pipeline restored = getEntity(pipeline.getId().toString());
    assertNotNull(restored);
    assertFalse(restored.getDeleted());
  }

  @Test
  void test_pipelineHardDelete(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_hard_delete"));
    request.setService(service.getFullyQualifiedName());

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline.getId());

    // Hard delete
    hardDeleteEntity(pipeline.getId().toString());

    // Should not be able to get after hard delete
    assertThrows(Exception.class, () -> getEntity(pipeline.getId().toString()));
    assertThrows(Exception.class, () -> getEntityIncludeDeleted(pipeline.getId().toString()));
  }

  @Test
  void test_hardDeletedPipelineLeavesNoRunsForItsNamesake(TestNamespace ns) throws Exception {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    Pipeline pipeline = createPipelineWithRun(service, ns.prefix("pipeline_runs_hard_delete"));

    hardDeleteEntity(pipeline.getId().toString());

    assertEquals(0, countStoredRuns(pipeline));
    assertEquals(0, countRuns(createPipelineNamed(service, pipeline.getName())));
  }

  @Test
  void test_hardDeletedServiceLeavesNoRunsForItsPipelinesNamesakes(TestNamespace ns)
      throws Exception {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    Pipeline pipeline = createPipelineWithRun(service, ns.prefix("pipeline_runs_service_delete"));

    SdkClients.adminClient()
        .pipelineServices()
        .delete(service.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    assertEquals(0, countStoredRuns(pipeline));
    PipelineService namesake = PipelineServiceTestFactory.createAirflow(ns, service.getName());
    assertEquals(0, countRuns(createPipelineNamed(namesake, pipeline.getName())));
  }

  @Test
  void test_createdPipelinesShowNoRunsLeftUnderTheirNames(TestNamespace ns) throws Exception {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    String single = ns.prefix("pipeline_runs_left_single");
    String bulk = ns.prefix("pipeline_runs_left_bulk");
    String bulkFqn = FullyQualifiedName.add(service.getFullyQualifiedName(), bulk);
    seedRunLeftBehind(FullyQualifiedName.add(service.getFullyQualifiedName(), single));
    seedRunLeftBehind(bulkFqn);

    Pipeline created = createPipelineNamed(service, single);
    SdkClients.adminClient()
        .pipelines()
        .bulkCreateOrUpdate(
            List.of(
                new CreatePipeline().withName(bulk).withService(service.getFullyQualifiedName())));

    assertEquals(0, countRuns(created));
    assertEquals(0, countRuns(SdkClients.adminClient().pipelines().getByName(bulkFqn)));
  }

  private Pipeline createPipelineWithRun(PipelineService service, String name) throws Exception {
    Pipeline pipeline = createPipelineNamed(service, name);
    SdkClients.adminClient()
        .pipelines()
        .addPipelineStatus(
            pipeline.getFullyQualifiedName(),
            new PipelineStatus()
                .withExecutionStatus(StatusType.Successful)
                .withTimestamp(System.currentTimeMillis() - 60_000));
    assertEquals(1, countRuns(pipeline));
    return pipeline;
  }

  private Pipeline createPipelineNamed(PipelineService service, String name) {
    return createEntity(
        new CreatePipeline().withName(name).withService(service.getFullyQualifiedName()));
  }

  private static void seedRunLeftBehind(String pipelineFqn) {
    String json =
        TestSuiteBootstrap.getConnectionType() == ConnectionType.POSTGRES
            ? "CAST(:json AS jsonb)"
            : ":json";
    String entityFQNHash = FullyQualifiedName.buildHash(pipelineFqn);
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate(
                        "INSERT INTO entity_extension_time_series"
                            + " (entityFQNHash, extension, jsonSchema, json)"
                            + " VALUES (:entityFQNHash, :extension, 'pipelineStatus', "
                            + json
                            + ")")
                    .bind("entityFQNHash", entityFQNHash)
                    .bind("extension", SHARED_TABLE_PIPELINE_RUNS)
                    .bind(
                        "json",
                        JsonUtils.pojoToJson(
                            new PipelineStatus()
                                .withExecutionStatus(StatusType.Successful)
                                .withTimestamp(System.currentTimeMillis() - 60_000)))
                    .execute());
    int seeded =
        TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle ->
                    handle
                        .createQuery(
                            "SELECT COUNT(*) FROM entity_extension_time_series"
                                + " WHERE entityFQNHash = :entityFQNHash AND extension = :extension")
                        .bind("entityFQNHash", entityFQNHash)
                        .bind("extension", SHARED_TABLE_PIPELINE_RUNS)
                        .mapTo(Integer.class)
                        .one());
    assertEquals(1, seeded);
  }

  /** Rows a pipeline's runs occupy in its own table, whatever the API would show. */
  private static int countStoredRuns(Pipeline pipeline) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT COUNT(*) FROM pipeline_status_time_series WHERE pipelineId = :id")
                    .bind("id", pipeline.getId().toString())
                    .mapTo(Integer.class)
                    .one());
  }

  private static int countRuns(Pipeline pipeline) throws Exception {
    return SdkClients.adminClient()
        .pipelines()
        .listPipelineStatuses(pipeline.getFullyQualifiedName(), 0L, System.currentTimeMillis())
        .getData()
        .size();
  }

  @Test
  void test_listPipelinesByService(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    // Create multiple pipelines under the same service
    for (int i = 0; i < 3; i++) {
      CreatePipeline request = new CreatePipeline();
      request.setName(ns.prefix("pipeline_list_" + i));
      request.setService(service.getFullyQualifiedName());
      createEntity(request);
    }

    // List all pipelines
    ListParams params = new ListParams();
    params.setLimit(100);
    params.setService(service.getFullyQualifiedName());
    ListResponse<Pipeline> response = listEntities(params);
    assertNotNull(response);

    // Count pipelines belonging to our service
    long serviceCount =
        response.getData().stream()
            .filter(
                p -> p.getService().getFullyQualifiedName().equals(service.getFullyQualifiedName()))
            .count();
    assertTrue(serviceCount >= 3);
  }

  @Test
  void test_pipelineTasksWithDots(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    // Task name with dots
    Task task =
        new Task()
            .withName("ta.sk.with.dots")
            .withDescription("Task with dots in name")
            .withSourceUrl("http://localhost:8080/tasks/dotted");

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_dotted_task"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(List.of(task));

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline.getTasks());
    assertEquals(1, pipeline.getTasks().size());
    assertEquals("ta.sk.with.dots", pipeline.getTasks().get(0).getName());
  }

  @Test
  void test_pipelineTaskWithOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    // Task with owner
    Task task =
        new Task()
            .withName("task_owned")
            .withDescription("Task with owner")
            .withSourceUrl("http://localhost:8080/tasks/owned")
            .withOwners(List.of(testUser1().getEntityReference()));

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_task_owner"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(List.of(task));

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline.getTasks());
    assertEquals(1, pipeline.getTasks().size());

    // Verify task has owner
    Task createdTask = pipeline.getTasks().get(0);
    assertNotNull(createdTask.getOwners());
    assertTrue(createdTask.getOwners().size() > 0);
  }

  @Test
  void test_pipelineUrlAndConcurrencyUpdate(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_url_update"));
    request.setService(service.getFullyQualifiedName());
    request.setSourceUrl("http://localhost:8080/initial");

    Pipeline pipeline = createEntity(request);
    assertEquals("http://localhost:8080/initial", pipeline.getSourceUrl());

    // Update URL and add concurrency
    pipeline.setSourceUrl("https://airflow.example.com/dag");
    pipeline.setConcurrency(10);

    Pipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals("https://airflow.example.com/dag", updated.getSourceUrl());
    assertEquals(Integer.valueOf(10), updated.getConcurrency());
  }

  @Test
  void test_pipelineTasksOverride(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    List<Task> initialTasks =
        Arrays.asList(
            new Task().withName("task1").withDescription("First task"),
            new Task().withName("task2").withDescription("Second task"));

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_override"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(initialTasks);

    Pipeline pipeline = createEntity(request);
    assertEquals(2, pipeline.getTasks().size());

    // Override with new task
    List<Task> newTasks =
        List.of(new Task().withName("newTask").withDescription("New task").withDisplayName("New"));

    pipeline.setTasks(newTasks);
    Pipeline updated = patchEntity(pipeline.getId().toString(), pipeline);

    // Verify tasks were overridden
    assertNotNull(updated.getTasks());
    assertEquals(1, updated.getTasks().size());
    assertEquals("newTask", updated.getTasks().get(0).getName());
  }

  @Test
  void test_addRemovePipelineTasks(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_add_remove"));
    request.setService(service.getFullyQualifiedName());

    Pipeline pipeline = createEntity(request);

    // Add tasks
    List<Task> tasks =
        Arrays.asList(
            new Task().withName("task1").withDescription("Task 1"),
            new Task().withName("task2").withDescription("Task 2"),
            new Task().withName("task3").withDescription("Task 3"));

    pipeline.setTasks(tasks);
    Pipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals(3, updated.getTasks().size());

    // Remove one task
    List<Task> reducedTasks =
        Arrays.asList(
            new Task().withName("task1").withDescription("Task 1"),
            new Task().withName("task3").withDescription("Task 3"));

    updated.setTasks(reducedTasks);
    Pipeline final_pipeline = patchEntity(updated.getId().toString(), updated);
    assertEquals(2, final_pipeline.getTasks().size());
  }

  @Test
  void test_pipelineDisplayName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_display"));
    request.setService(service.getFullyQualifiedName());
    request.setDisplayName("My Display Pipeline");

    Pipeline pipeline = createEntity(request);
    assertEquals("My Display Pipeline", pipeline.getDisplayName());

    // Update display name
    pipeline.setDisplayName("Updated Display Name");
    Pipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals("Updated Display Name", updated.getDisplayName());
  }

  @Test
  void test_pipelineGetByName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_by_name"));
    request.setService(service.getFullyQualifiedName());
    request.setDescription("Pipeline for getByName test");

    Pipeline pipeline = createEntity(request);

    // Get by FQN
    Pipeline fetched = getEntityByName(pipeline.getFullyQualifiedName());
    assertNotNull(fetched);
    assertEquals(pipeline.getId(), fetched.getId());
    assertEquals(pipeline.getName(), fetched.getName());
    assertEquals(pipeline.getDescription(), fetched.getDescription());
  }

  @Test
  void test_pipelineFQNFormat(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    String pipelineName = ns.prefix("pipeline_fqn");
    request.setName(pipelineName);
    request.setService(service.getFullyQualifiedName());

    Pipeline pipeline = createEntity(request);

    // Verify FQN format: service.pipeline
    String expectedFQN = service.getFullyQualifiedName() + "." + pipelineName;
    assertEquals(expectedFQN, pipeline.getFullyQualifiedName());
  }

  @Test
  void test_pipelinePagination(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    // Create multiple pipelines
    for (int i = 0; i < 5; i++) {
      CreatePipeline request = new CreatePipeline();
      request.setName(ns.prefix("pagination_" + i));
      request.setService(service.getFullyQualifiedName());
      createEntity(request);
    }

    // List with limit
    ListParams params = new ListParams();
    params.setLimit(2);
    ListResponse<Pipeline> response = listEntities(params);
    assertNotNull(response);
    assertTrue(response.getData().size() <= 2);
  }

  @Test
  void get_pipelineSummariesFiltersAndPaginates_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    String namePrefix = ns.prefix("pipeline_summary_page");
    Set<UUID> expectedIds = new HashSet<>();

    for (int i = 0; i < 3; i++) {
      CreatePipeline request = new CreatePipeline();
      request.setName(namePrefix + "_" + i);
      request.setService(service.getFullyQualifiedName());
      expectedIds.add(createEntity(request).getId());
    }

    ResultList<PipelineSummary> firstPage =
        listPipelineSummaries(client, service.getName(), namePrefix, 2, null);

    assertEquals(3, firstPage.getPaging().getTotal());
    assertEquals(2, firstPage.getData().size());
    assertNotNull(firstPage.getPaging().getAfter());

    ResultList<PipelineSummary> secondPage =
        listPipelineSummaries(
            client, service.getName(), namePrefix, 2, firstPage.getPaging().getAfter());

    assertEquals(3, secondPage.getPaging().getTotal());
    assertEquals(1, secondPage.getData().size());
    Set<UUID> actualIds = new HashSet<>();
    firstPage.getData().forEach(summary -> actualIds.add(summary.getPipelineId()));
    secondPage.getData().forEach(summary -> actualIds.add(summary.getPipelineId()));
    assertEquals(expectedIds, actualIds);
  }

  @Test
  void get_pipelineSummariesBeforeCursorReturnsPreviousPage_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    String namePrefix = ns.prefix("pipeline_summary_before");
    for (int i = 0; i < 3; i++) {
      createEntity(
          new CreatePipeline()
              .withName(namePrefix + "_" + i)
              .withService(service.getFullyQualifiedName()));
    }

    ResultList<PipelineSummary> firstPage =
        listPipelineSummaries(client, service.getName(), namePrefix, 1, null);
    ResultList<PipelineSummary> secondPage =
        listPipelineSummaries(
            client, service.getName(), namePrefix, 1, firstPage.getPaging().getAfter());
    ResultList<PipelineSummary> thirdPage =
        listPipelineSummaries(
            client, service.getName(), namePrefix, 1, secondPage.getPaging().getAfter());
    assertNotNull(thirdPage.getPaging().getBefore());

    ResultList<PipelineSummary> previousPage =
        listPipelineSummaries(
            client, service.getName(), namePrefix, 1, thirdPage.getPaging().getBefore(), null);

    assertEquals(1, previousPage.getData().size());
    assertEquals(
        secondPage.getData().get(0).getPipelineId(), previousPage.getData().get(0).getPipelineId());
    assertEquals(secondPage.getPaging().getBefore(), previousPage.getPaging().getBefore());
    assertEquals(secondPage.getPaging().getAfter(), previousPage.getPaging().getAfter());

    ResultList<PipelineSummary> invalidBefore =
        listPipelineSummaries(client, service.getName(), namePrefix, 1, "not-a-cursor", null);
    assertEquals(
        firstPage.getData().get(0).getPipelineId(), invalidBefore.getData().get(0).getPipelineId());

    ResultList<PipelineSummary> negativeBefore =
        listPipelineSummaries(
            client, service.getName(), namePrefix, 1, RestUtil.encodeCursor("-1"), null);
    assertEquals(
        firstPage.getData().get(0).getPipelineId(),
        negativeBefore.getData().get(0).getPipelineId());

    InvalidRequestException bothCursors =
        assertThrows(
            InvalidRequestException.class,
            () ->
                listPipelineSummaries(
                    client,
                    service.getName(),
                    namePrefix,
                    1,
                    thirdPage.getPaging().getBefore(),
                    firstPage.getPaging().getAfter()));
    assertEquals(400, bothCursors.getStatusCode());
    assertTrue(
        bothCursors
            .getResponseBody()
            .contains("Only one of before or after query parameter allowed"),
        bothCursors.getResponseBody());
  }

  @Test
  void get_pipelineSummaryLastRunTimeIsExecutionEndNotLogicalDate_200_OK(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    final Pipeline pipeline =
        createEntity(
            new CreatePipeline()
                .withName(ns.prefix("pipeline_summary_last_run"))
                .withService(service.getFullyQualifiedName()));
    final long endTime = System.currentTimeMillis();
    final long logicalDate = endTime - Duration.ofDays(30).toMillis();
    client
        .pipelines()
        .addPipelineStatus(
            pipeline.getFullyQualifiedName(),
            new PipelineStatus()
                .withTimestamp(logicalDate)
                .withEndTime(endTime)
                .withExecutionStatus(StatusType.Failed));

    final ResultList<PipelineSummary> summaries =
        listPipelineSummaries(client, service.getName(), pipeline.getName(), 10, null);

    assertEquals(1, summaries.getData().size());
    final PipelineSummary summary = summaries.getData().getFirst();
    assertEquals(endTime, summary.getLastRunTime());
    assertEquals(PipelineSummary.LastRunStatus.FAILED, summary.getLastRunStatus());
  }

  /**
   * The landing page's pipeline status card reads one summary page per status of each pipeline's
   * latest run, and shows a failed run's error from the status endpoint.
   */
  @Test
  void get_pipelineSummariesFilterByLatestRunStatusAndRunsKeepTheirError_200_OK(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    final String namePrefix = ns.prefix("pipeline_summary_status");
    final String failureMessage = "Task load_dim_user failed: permission denied";
    final long now = System.currentTimeMillis();
    final Pipeline failed =
        createPipelineWithRuns(
            client,
            service,
            namePrefix + "_failed",
            run(now, StatusType.Failed)
                .withError(new ExecutionError().withErrorMessage(failureMessage)));
    final Pipeline succeeded =
        createPipelineWithRuns(
            client, service, namePrefix + "_succeeded", run(now, StatusType.Successful));
    final Pipeline recovered =
        createPipelineWithRuns(
            client,
            service,
            namePrefix + "_recovered",
            run(now - Duration.ofHours(1).toMillis(), StatusType.Failed),
            run(now, StatusType.Successful));

    final ResultList<PipelineSummary> failures =
        listPipelineSummaries(client, service.getName(), namePrefix, StatusType.Failed);
    final ResultList<PipelineSummary> successes =
        listPipelineSummaries(client, service.getName(), namePrefix, StatusType.Successful);
    final PipelineStatus failedRun =
        client
            .pipelines()
            .listPipelineStatuses(failed.getFullyQualifiedName(), 0L, now)
            .getData()
            .getFirst();

    assertEquals(1, failures.getPaging().getTotal());
    assertEquals(failed.getId(), failures.getData().getFirst().getPipelineId());
    assertEquals(
        PipelineSummary.LastRunStatus.FAILED, failures.getData().getFirst().getLastRunStatus());
    assertEquals(2, successes.getPaging().getTotal());
    assertEquals(
        Set.of(succeeded.getId(), recovered.getId()),
        successes.getData().stream().map(PipelineSummary::getPipelineId).collect(toSet()));
    assertTrue(
        successes.getData().stream()
            .allMatch(
                summary -> summary.getLastRunStatus() == PipelineSummary.LastRunStatus.SUCCESSFUL));
    assertEquals(StatusType.Failed, failedRun.getExecutionStatus());
    assertEquals(failureMessage, failedRun.getError().getErrorMessage());
  }

  private static PipelineStatus run(long timestamp, StatusType executionStatus) {
    return new PipelineStatus().withTimestamp(timestamp).withExecutionStatus(executionStatus);
  }

  private Pipeline createPipelineWithRuns(
      OpenMetadataClient client, PipelineService service, String name, PipelineStatus... runs) {
    final Pipeline pipeline =
        createEntity(
            new CreatePipeline().withName(name).withService(service.getFullyQualifiedName()));
    for (PipelineStatus run : runs) {
      client.pipelines().addPipelineStatus(pipeline.getFullyQualifiedName(), run);
    }
    return pipeline;
  }

  private ResultList<PipelineSummary> listPipelineSummaries(
      OpenMetadataClient client, String service, String search, StatusType status) {
    return listPipelineSummaries(
        client, service, search, "&status=" + encodeQueryValue(status.value()));
  }

  /**
   * Airflow keys a run by its logical date. A backfill of a 30-day-old slot that ran last is the
   * latest run; a run keyed now that started two hours ago is not
   * (ADR:2026-12-10-pipeline-runs-are-ordered-by-their-start-time).
   */
  @Test
  void put_pipelineStatus_latestRunIsTheOneThatStartedLast_200_OK(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    final Pipeline pipeline =
        createEntity(
            new CreatePipeline()
                .withName(ns.prefix("pipeline_latest_run_start"))
                .withService(service.getFullyQualifiedName())
                .withTasks(List.of(new Task().withName("task1"))));
    final String fqn = pipeline.getFullyQualifiedName();
    final long now = System.currentTimeMillis();
    final long scheduledSlot = now - Duration.ofHours(1).toMillis();
    final long backfilledSlot = now - Duration.ofDays(30).toMillis();
    final long backfillStart = now - Duration.ofMinutes(10).toMillis();
    client
        .pipelines()
        .addPipelineStatus(
            fqn,
            airflowRun(
                scheduledSlot, StatusType.Successful, now - Duration.ofMinutes(50).toMillis()));
    client
        .pipelines()
        .addPipelineStatus(fqn, airflowRun(backfilledSlot, StatusType.Failed, backfillStart));
    client
        .pipelines()
        .addPipelineStatus(
            fqn, airflowRun(now, StatusType.Successful, now - Duration.ofHours(2).toMillis()));

    final PipelineStatus latest =
        client.pipelines().getByName(fqn, "pipelineStatus").getPipelineStatus();
    assertEquals(backfilledSlot, latest.getTimestamp());
    assertEquals(backfillStart, latest.getStartTime(), "The server sets it from the task");

    final ResultList<PipelineSummary> summaries =
        listPipelineSummaries(client, service.getName(), pipeline.getName(), 10, null);
    assertEquals(
        PipelineSummary.LastRunStatus.FAILED, summaries.getData().getFirst().getLastRunStatus());
    final String failedOnly =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/pipelines/summary?service="
                    + encodeQueryValue(service.getName())
                    + "&search="
                    + encodeQueryValue(pipeline.getName())
                    + "&status=Failed",
                null);
    assertEquals(
        1,
        JsonUtils.readValue(failedOnly, new TypeReference<ResultList<PipelineSummary>>() {})
            .getData()
            .size());

    final List<Long> lastThreeHours =
        client
            .pipelines()
            .listPipelineStatuses(fqn, now - Duration.ofHours(3).toMillis(), now)
            .getData()
            .stream()
            .map(PipelineStatus::getTimestamp)
            .toList();
    assertEquals(List.of(backfilledSlot, scheduledSlot, now), lastThreeHours);
  }

  private static PipelineStatus airflowRun(
      final long logicalDate, final StatusType status, final long taskStart) {
    return new PipelineStatus()
        .withTimestamp(logicalDate)
        .withExecutionStatus(status)
        .withTaskStatus(
            List.of(
                new Status()
                    .withName("task1")
                    .withExecutionStatus(status)
                    .withStartTime(taskStart)
                    .withEndTime(taskStart + 60_000L)));
  }

  /**
   * A run that started before the latest one, sent alone or in a batch, leaves the latest run in
   * the pipeline's search document and in the bulk response. A client that knows a run's key finds
   * it by key range whenever it started (ADR:2026-12-10-pipeline-runs-are-ordered-by-their-start-time).
   */
  @Test
  void put_pipelineStatus_runThatStartedEarlierKeepsTheLatest_200_OK(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    final Pipeline pipeline =
        createEntity(
            new CreatePipeline()
                .withName(ns.prefix("pipeline_earlier_run_keeps_latest"))
                .withService(service.getFullyQualifiedName())
                .withTasks(List.of(new Task().withName("task1"))));
    final String fqn = pipeline.getFullyQualifiedName();
    final long now = System.currentTimeMillis();
    final long latestKey = now - Duration.ofHours(1).toMillis();
    client
        .pipelines()
        .addPipelineStatus(
            fqn,
            airflowRun(latestKey, StatusType.Successful, now - Duration.ofMinutes(10).toMillis()));
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> Long.valueOf(latestKey).equals(searchDocRunKey(client, pipeline)));

    client
        .pipelines()
        .addPipelineStatus(
            fqn, airflowRun(now, StatusType.Failed, now - Duration.ofHours(2).toMillis()));
    final Pipeline bulkResponse =
        client
            .pipelines()
            .addBulkPipelineStatus(
                fqn,
                List.of(
                    airflowRun(
                        now + 60_000L, StatusType.Failed, now - Duration.ofHours(3).toMillis())));

    assertEquals(latestKey, bulkResponse.getPipelineStatus().getTimestamp());
    Awaitility.await()
        .during(Duration.ofSeconds(3))
        .atMost(Duration.ofSeconds(10))
        .until(() -> Long.valueOf(latestKey).equals(searchDocRunKey(client, pipeline)));
    final String byKey =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/pipelines/"
                    + encodeQueryValue(fqn)
                    + "/status?startTs=0&endTs="
                    + now
                    + "&minTimestamp="
                    + now
                    + "&maxTimestamp="
                    + now,
                null);
    assertEquals(
        List.of(now),
        JsonUtils.readValue(byKey, new TypeReference<ResultList<PipelineStatus>>() {})
            .getData()
            .stream()
            .map(PipelineStatus::getTimestamp)
            .toList(),
        "A run keyed now that started two hours ago is found by its key");
  }

  private static Long searchDocRunKey(final OpenMetadataClient client, final Pipeline pipeline) {
    final String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/search/query?q=id:"
                    + pipeline.getId()
                    + "&index=pipeline_search_index&from=0&size=1",
                null);
    final JsonNode hits = JsonUtils.readTree(response).path("hits").path("hits");
    final JsonNode key =
        hits.isEmpty() ? null : hits.get(0).path("_source").path("pipelineStatus").get("timestamp");
    return key == null ? null : key.asLong();
  }

  @Test
  void listPipelineSummaries_serviceTypeFilterIsBound(TestNamespace ns) {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_summary_service_type"));
    request.setService(service.getFullyQualifiedName());
    Pipeline pipeline = createEntity(request);
    PipelineRepository repository =
        (PipelineRepository) Entity.getEntityRepository(Entity.PIPELINE);

    ListFilter validFilter =
        new ListFilter(Include.NON_DELETED)
            .addQueryParam("search", pipeline.getName())
            .addQueryParam("serviceType", "Airflow");
    ResultList<PipelineSummary> validResult =
        repository.listPipelineSummaries(
            null, null, Fields.EMPTY_FIELDS, validFilter, 10, null, null);
    assertEquals(1, validResult.getPaging().getTotal());
    assertEquals(pipeline.getId(), validResult.getData().get(0).getPipelineId());

    ListFilter injectionFilter =
        new ListFilter(Include.NON_DELETED)
            .addQueryParam("search", pipeline.getName())
            .addQueryParam("serviceType", "Airflow' OR '1'='1");
    ResultList<PipelineSummary> injectionResult =
        repository.listPipelineSummaries(
            null, null, Fields.EMPTY_FIELDS, injectionFilter, 10, null, null);
    assertEquals(0, injectionResult.getPaging().getTotal());
    assertTrue(injectionResult.getData().isEmpty());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        PIPELINE_METRICS_PATH,
        "/v1/pipelines/summary",
        "/v1/pipelines/executionTrend?startTs=0&endTs=" + AGGREGATE_WINDOW_END_TS,
        "/v1/pipelines/runtimeTrend?startTs=0&endTs=" + AGGREGATE_WINDOW_END_TS
      })
  void get_pipelineAggregate_deniedViewBasic_403(final String path, final TestNamespace ns) {
    final OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(ns, Entity.PIPELINE, MetadataOperation.VIEW_BASIC);

    assertHttpStatusFor(denied, 403, HttpMethod.GET, path, null);
  }

  static Stream<Arguments> principalsAllowedToViewPipelines() {
    return Stream.of(
        principal("admin", ns -> SdkClients.adminClient()),
        principal("ingestion-bot", ns -> SdkClients.ingestionBotClient()),
        principal("DataConsumer role", ns -> clientWithRole(ns, "DataConsumer")),
        principal("DataSteward role", ns -> clientWithRole(ns, "DataSteward")),
        principal("user without roles or teams", ns -> SdkClients.user3Client()));
  }

  @ParameterizedTest
  @MethodSource("principalsAllowedToViewPipelines")
  void get_pipelineMetrics_allowedPrincipal_200(
      final Function<TestNamespace, OpenMetadataClient> principal, final TestNamespace ns) {
    final String serviceName = createMetricsPipelineService(ns);
    final PipelineMetrics metrics = getPipelineMetrics(principal.apply(ns), serviceName);

    assertTrue(metrics.getDataAvailable());
    assertEquals(1, metrics.getTotalPipelines());
    assertNull(metrics.getErrorMessage());
  }

  @Test
  void get_pipelineMetrics_denyConditionedOnEntityTag_200(final TestNamespace ns) {
    final String serviceName = createMetricsPipelineService(ns);
    final OpenMetadataClient deniedOnTaggedPipelines =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns, Entity.PIPELINE, MetadataOperation.VIEW_BASIC, "matchAnyTag('PII.Sensitive')");

    final PipelineMetrics metrics = getPipelineMetrics(deniedOnTaggedPipelines, serviceName);

    assertTrue(metrics.getDataAvailable());
    assertEquals(1, metrics.getTotalPipelines());
  }

  @Test
  void get_pipelineMetrics_denyUnlessOwner_403(final TestNamespace ns) {
    final OpenMetadataClient deniedUnlessOwner =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns, Entity.PIPELINE, MetadataOperation.VIEW_BASIC, "!isOwner()");

    assertHttpStatusFor(deniedUnlessOwner, 403, HttpMethod.GET, PIPELINE_METRICS_PATH, null);
  }

  @Test
  void get_pipelineMetricsWithServiceTypeFilterWorks(TestNamespace ns) {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_metrics_service_type"));
    request.setService(service.getFullyQualifiedName());
    createEntity(request);
    PipelineRepository repository =
        (PipelineRepository) Entity.getEntityRepository(Entity.PIPELINE);

    // Regression: a single MySQL-only JSON_UNQUOTE/JSON_EXTRACT serviceType fragment was spliced
    // into the PostgreSQL query variants of getPipelineMetricsData and getServiceBreakdown, so
    // filtering by serviceType failed on Postgres with dataAvailable=false + "Database
    // unavailable". The fragment is now dialect-specific; the query must succeed on both dialects.
    PipelineMetrics metrics =
        repository.getPipelineMetrics(
            null, service.getName(), "Airflow", null, null, null, null, null, null);
    assertTrue(
        metrics.getDataAvailable(), "metrics must be available when filtering by serviceType");
    assertNull(metrics.getErrorMessage(), "no error expected when filtering by serviceType");
    assertEquals(1, metrics.getTotalPipelines());
    assertEquals(1, metrics.getServiceCount());
    assertFalse(metrics.getServiceBreakdown().isEmpty());

    // Non-matching serviceType: the query must still succeed (no dialect error) and match nothing.
    PipelineMetrics noMatch =
        repository.getPipelineMetrics(
            null, service.getName(), "GluePipeline", null, null, null, null, null, null);
    assertTrue(
        noMatch.getDataAvailable(), "query must succeed even with a non-matching serviceType");
    assertNull(noMatch.getErrorMessage());
    assertEquals(0, noMatch.getTotalPipelines());

    // Injection-style value is bound as a parameter, matching nothing on both dialects.
    PipelineMetrics injected =
        repository.getPipelineMetrics(
            null, service.getName(), "Airflow' OR '1'='1", null, null, null, null, null, null);
    assertTrue(injected.getDataAvailable());
    assertNull(injected.getErrorMessage());
    assertEquals(0, injected.getTotalPipelines());
  }

  @Test
  void get_pipelineExecutionTrendWithServiceTypeFilterWorks(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_exec_trend_service_type"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(Arrays.asList(new Task().withName("task1").withDescription("Task 1")));
    Pipeline pipeline = createEntity(request);

    long timestamp = System.currentTimeMillis();
    Status taskStatus =
        new Status()
            .withName("task1")
            .withExecutionStatus(StatusType.Successful)
            .withStartTime(timestamp)
            .withEndTime(timestamp + 60_000L);
    PipelineStatus pipelineStatus =
        new PipelineStatus()
            .withExecutionStatus(StatusType.Successful)
            .withTimestamp(timestamp)
            .withEndTime(timestamp + 60_000L)
            .withTaskStatus(Arrays.asList(taskStatus));
    client.pipelines().addPipelineStatus(pipeline.getFullyQualifiedName(), pipelineStatus);

    PipelineRepository repository =
        (PipelineRepository) Entity.getEntityRepository(Entity.PIPELINE);
    long startTs = timestamp - 60_000L;
    long endTs = timestamp + 120_000L;

    // Regression: the same MySQL-only serviceType fragment was spliced into the PostgreSQL variant
    // of getExecutionTrendData. The query must succeed on both dialects.
    PipelineExecutionTrendList trend =
        repository.getPipelineExecutionTrend(
            startTs, endTs, null, service.getName(), "Airflow", null, null, null, null, null, null);
    assertNull(trend.getErrorMessage(), "execution trend must not error with serviceType filter");
    assertTrue(
        trend.getDataAvailable(), "execution trend must surface data with serviceType filter");
    assertFalse(trend.getData().isEmpty());

    PipelineExecutionTrendList noMatch =
        repository.getPipelineExecutionTrend(
            startTs,
            endTs,
            null,
            service.getName(),
            "GluePipeline",
            null,
            null,
            null,
            null,
            null,
            null);
    assertNull(
        noMatch.getErrorMessage(), "non-matching serviceType must not raise a dialect error");
    assertTrue(noMatch.getData().isEmpty());
  }

  /** One successful and one failed run on the same day count once each for that day. */
  @Test
  void get_pipelineExecutionTrend_countsSuccessAndFailurePerDay(TestNamespace ns) {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    long timestamp = System.currentTimeMillis();
    addRun(trendPipeline(ns, service, "exec_trend_ok"), StatusType.Successful, timestamp);
    addRun(trendPipeline(ns, service, "exec_trend_failed"), StatusType.Failed, timestamp);

    PipelineRepository repository =
        (PipelineRepository) Entity.getEntityRepository(Entity.PIPELINE);
    PipelineExecutionTrendList trend =
        repository.getPipelineExecutionTrend(
            timestamp - 60_000L,
            timestamp + 120_000L,
            null,
            service.getName(),
            null,
            null,
            null,
            null,
            null,
            null,
            null);

    assertNull(trend.getErrorMessage());
    List<PipelineExecutionTrend> days =
        trend.getData().stream().filter(day -> day.getTotalCount() > 0).toList();
    assertEquals(1, days.size(), "both runs fall on one day: " + days);
    assertEquals(1, days.getFirst().getSuccessCount());
    assertEquals(1, days.getFirst().getFailedCount());
    assertEquals(2, days.getFirst().getTotalCount());
  }

  /** Two pipelines that each run once on a day count as two pipelines for that day. */
  @Test
  void get_pipelineRuntimeTrend_countsTotalPipelinesPerDay(TestNamespace ns) {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    long timestamp = System.currentTimeMillis();
    addRun(trendPipeline(ns, service, "runtime_trend_a"), StatusType.Successful, timestamp);
    addRun(trendPipeline(ns, service, "runtime_trend_b"), StatusType.Successful, timestamp);

    PipelineRepository repository =
        (PipelineRepository) Entity.getEntityRepository(Entity.PIPELINE);
    PipelineRuntimeTrendList trend =
        repository.getPipelineRuntimeTrend(
            timestamp - 60_000L,
            timestamp + 120_000L,
            null,
            service.getName(),
            null,
            null,
            null,
            null,
            null,
            null,
            null);

    assertNull(trend.getErrorMessage());
    List<PipelineRuntimeTrend> days =
        trend.getData().stream().filter(day -> day.getTotalPipelines() > 0).toList();
    assertEquals(1, days.size(), "both runs fall on one day: " + days);
    assertEquals(2, days.getFirst().getTotalPipelines());
  }

  private Pipeline trendPipeline(TestNamespace ns, PipelineService service, String name) {
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix(name));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(List.of(new Task().withName("task1").withDescription("Task 1")));
    return createEntity(request);
  }

  private static void addRun(Pipeline pipeline, StatusType status, long timestamp) {
    PipelineStatus run =
        new PipelineStatus()
            .withExecutionStatus(status)
            .withTimestamp(timestamp)
            .withEndTime(timestamp + 60_000L)
            .withTaskStatus(
                List.of(
                    new Status()
                        .withName("task1")
                        .withExecutionStatus(status)
                        .withStartTime(timestamp)
                        .withEndTime(timestamp + 60_000L)));
    SdkClients.adminClient().pipelines().addPipelineStatus(pipeline.getFullyQualifiedName(), run);
  }

  @Test
  void get_pipelineRuntimeTrendWithServiceTypeFilterWorks(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_runtime_trend_service_type"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(Arrays.asList(new Task().withName("task1").withDescription("Task 1")));
    Pipeline pipeline = createEntity(request);

    long startTime = System.currentTimeMillis();
    long endTime = startTime + 600_000L;
    Status taskStatus =
        new Status()
            .withName("task1")
            .withExecutionStatus(StatusType.Successful)
            .withStartTime(startTime)
            .withEndTime(endTime);
    PipelineStatus pipelineStatus =
        new PipelineStatus()
            .withExecutionStatus(StatusType.Successful)
            .withTimestamp(endTime)
            .withEndTime(endTime)
            .withTaskStatus(Arrays.asList(taskStatus));
    client.pipelines().addPipelineStatus(pipeline.getFullyQualifiedName(), pipelineStatus);

    PipelineRepository repository =
        (PipelineRepository) Entity.getEntityRepository(Entity.PIPELINE);
    long startTs = startTime - 60_000L;
    long endTs = endTime + 60_000L;

    // Regression: the same MySQL-only serviceType fragment was spliced into the PostgreSQL variant
    // of getRuntimeTrendData. The query must succeed on both dialects.
    PipelineRuntimeTrendList trend =
        repository.getPipelineRuntimeTrend(
            startTs, endTs, null, service.getName(), "Airflow", null, null, null, null, null, null);
    assertNull(trend.getErrorMessage(), "runtime trend must not error with serviceType filter");
    assertTrue(trend.getDataAvailable(), "runtime trend must surface data with serviceType filter");
    assertFalse(trend.getData().isEmpty());

    PipelineRuntimeTrendList noMatch =
        repository.getPipelineRuntimeTrend(
            startTs,
            endTs,
            null,
            service.getName(),
            "GluePipeline",
            null,
            null,
            null,
            null,
            null,
            null);
    assertNull(
        noMatch.getErrorMessage(), "non-matching serviceType must not raise a dialect error");
    assertTrue(noMatch.getData().isEmpty());
  }

  @Test
  void test_pipelineWithOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_with_owner"));
    request.setService(service.getFullyQualifiedName());
    request.setOwners(List.of(testUser1().getEntityReference()));

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline.getOwners());
    assertTrue(pipeline.getOwners().size() > 0);
  }

  @Test
  void test_pipelineWithDownstreamTasks(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    // Create tasks with dependencies (DAG structure)
    List<Task> tasks =
        Arrays.asList(
            new Task().withName("extract").withDescription("Extract data"),
            new Task()
                .withName("transform")
                .withDescription("Transform data")
                .withDownstreamTasks(List.of("extract")),
            new Task()
                .withName("load")
                .withDescription("Load data")
                .withDownstreamTasks(List.of("transform")));

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_dag"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(tasks);

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline.getTasks());
    assertEquals(3, pipeline.getTasks().size());

    // Verify downstream tasks are preserved
    Task transformTask =
        pipeline.getTasks().stream()
            .filter(t -> "transform".equals(t.getName()))
            .findFirst()
            .orElse(null);
    assertNotNull(transformTask);
    assertNotNull(transformTask.getDownstreamTasks());
    assertTrue(transformTask.getDownstreamTasks().contains("extract"));
  }

  @Test
  void put_pipelineStatus_200_OK(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_status"));
    request.setService(service.getFullyQualifiedName());

    List<Task> tasks =
        Arrays.asList(
            new Task().withName("task1").withDescription("First task"),
            new Task().withName("task2").withDescription("Second task"));
    request.setTasks(tasks);

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline);

    // Create pipeline status with task statuses
    Status t1Status = new Status().withName("task1").withExecutionStatus(StatusType.Successful);
    Status t2Status = new Status().withName("task2").withExecutionStatus(StatusType.Failed);

    PipelineStatus pipelineStatus =
        new PipelineStatus()
            .withExecutionStatus(StatusType.Failed)
            .withTimestamp(System.currentTimeMillis())
            .withTaskStatus(Arrays.asList(t1Status, t2Status));

    // Update pipeline with status
    java.util.Map<String, Object> statusData = new java.util.HashMap<>();
    statusData.put("executionStatus", pipelineStatus.getExecutionStatus().value());
    statusData.put("timestamp", pipelineStatus.getTimestamp());
    statusData.put("taskStatus", pipelineStatus.getTaskStatus());

    // addPipelineStatus expects FQN, not ID
    client.pipelines().addPipelineStatus(pipeline.getFullyQualifiedName(), pipelineStatus);

    // Retrieve pipeline with status
    Pipeline updatedPipeline =
        client.pipelines().get(pipeline.getId().toString(), "pipelineStatus");
    assertNotNull(updatedPipeline.getPipelineStatus());
    assertEquals(StatusType.Failed, updatedPipeline.getPipelineStatus().getExecutionStatus());
  }

  @Test
  void put_pipelineInvalidStatus_4xx(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_invalid_status"));
    request.setService(service.getFullyQualifiedName());

    List<Task> tasks = Arrays.asList(new Task().withName("task1").withDescription("Task 1"));
    request.setTasks(tasks);

    Pipeline pipeline = createEntity(request);

    // Create status with invalid task name
    Status invalidTaskStatus =
        new Status().withName("invalidTask").withExecutionStatus(StatusType.Failed);

    PipelineStatus pipelineStatus =
        new PipelineStatus()
            .withExecutionStatus(StatusType.Failed)
            .withTimestamp(System.currentTimeMillis())
            .withTaskStatus(Arrays.asList(invalidTaskStatus));

    // Should fail because task name doesn't exist
    assertThrows(
        Exception.class,
        () -> client.pipelines().addPipelineStatus(pipeline.getId().toString(), pipelineStatus),
        "Adding status with invalid task name should fail");
  }

  @Test
  void patch_pipelineTasksUpdate_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_patch_tasks"));
    request.setService(service.getFullyQualifiedName());
    request.setDescription("Initial description");

    List<Task> initialTasks =
        Arrays.asList(
            new Task().withName("task1").withDescription("Task 1"),
            new Task().withName("task2").withDescription("Task 2"));
    request.setTasks(initialTasks);

    Pipeline pipeline = createEntity(request);
    assertEquals(2, pipeline.getTasks().size());
    assertEquals("Initial description", pipeline.getDescription());

    // Add a new task and update description
    List<Task> updatedTasks =
        Arrays.asList(
            new Task().withName("task1").withDescription("Task 1"),
            new Task().withName("task2").withDescription("Task 2"),
            new Task().withName("task3").withDescription("Task 3"));

    pipeline.setTasks(updatedTasks);
    pipeline.setDescription("Updated description");

    Pipeline patched = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals(3, patched.getTasks().size());
    assertEquals("Updated description", patched.getDescription());
  }

  @Test
  void test_pipelineScheduleInterval_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_schedule_interval"));
    request.setService(service.getFullyQualifiedName());

    // Test various schedule interval formats
    String[] schedules = {"0 0 * * *", "@daily", "@hourly", "*/5 * * * *"};

    for (String schedule : schedules) {
      request.setName(ns.prefix("pipeline_schedule_" + schedule.replace(" ", "_")));
      request.setScheduleInterval(schedule);

      Pipeline pipeline = createEntity(request);
      assertNotNull(pipeline);
      assertEquals(schedule, pipeline.getScheduleInterval());
    }
  }

  @Test
  void test_pipelineScheduleIntervalUpdate_200_OK(TestNamespace ns) {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_schedule_interval"));
    request.setService(service.getFullyQualifiedName());
    request.setScheduleInterval("0 2 * * *");

    Pipeline pipeline = createEntity(request);
    assertEquals("0 2 * * *", pipeline.getScheduleInterval());

    // A cadence-only change must be stored, not just echoed in the response
    pipeline.setScheduleInterval("0 */6 * * *");
    Pipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals("0 */6 * * *", updated.getScheduleInterval());

    Pipeline stored = getEntity(pipeline.getId().toString());
    assertEquals("0 */6 * * *", stored.getScheduleInterval());
    assertTrue(stored.getVersion() > pipeline.getVersion());
  }

  @Test
  void test_pipelineConcurrency_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_concurrency"));
    request.setService(service.getFullyQualifiedName());
    request.setConcurrency(5);

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline);
    assertEquals(Integer.valueOf(5), pipeline.getConcurrency());

    // Update concurrency
    pipeline.setConcurrency(10);
    Pipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals(Integer.valueOf(10), updated.getConcurrency());
  }

  @Test
  void test_pipelineStartDate_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_start_date"));
    request.setService(service.getFullyQualifiedName());

    java.util.Date startDate = new java.util.Date();
    request.setStartDate(startDate);

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline);
    assertNotNull(pipeline.getStartDate());
  }

  @Test
  void test_pipelineWithDifferentServices_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    PipelineService airflowService = PipelineServiceTestFactory.createAirflow(ns);
    PipelineService glueService = PipelineServiceTestFactory.createGlue(ns);

    // Create pipeline with Airflow service
    CreatePipeline airflowRequest = new CreatePipeline();
    airflowRequest.setName(ns.prefix("airflow_pipeline"));
    airflowRequest.setService(airflowService.getFullyQualifiedName());
    Pipeline airflowPipeline = createEntity(airflowRequest);
    assertNotNull(airflowPipeline);
    assertEquals(
        airflowService.getFullyQualifiedName(),
        airflowPipeline.getService().getFullyQualifiedName());

    // Create pipeline with Glue service
    CreatePipeline glueRequest = new CreatePipeline();
    glueRequest.setName(ns.prefix("glue_pipeline"));
    glueRequest.setService(glueService.getFullyQualifiedName());
    Pipeline gluePipeline = createEntity(glueRequest);
    assertNotNull(gluePipeline);
    assertEquals(
        glueService.getFullyQualifiedName(), gluePipeline.getService().getFullyQualifiedName());
  }

  @Test
  void test_pipelineTaskDescriptionUpdate(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    List<Task> tasks =
        Arrays.asList(
            new Task().withName("task1").withDescription("Original description"),
            new Task().withName("task2").withDescription("Original description 2"));

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_task_desc"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(tasks);

    Pipeline pipeline = createEntity(request);
    assertEquals("Original description", pipeline.getTasks().get(0).getDescription());

    // Update task description
    List<Task> updatedTasks =
        Arrays.asList(
            new Task().withName("task1").withDescription("Updated description"),
            new Task().withName("task2").withDescription("Original description 2"));

    pipeline.setTasks(updatedTasks);
    Pipeline updated = patchEntity(pipeline.getId().toString(), pipeline);

    assertEquals("Updated description", updated.getTasks().get(0).getDescription());
    assertEquals("Original description 2", updated.getTasks().get(1).getDescription());
  }

  @Test
  void test_taskWithADotInItsName_recordsItsChangeUnderTheQuotedName(TestNamespace ns) {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_dotted_task"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(List.of(new Task().withName("extract.load").withDescription("Original")));
    Pipeline pipeline = createEntity(request);

    pipeline.setTasks(List.of(new Task().withName("extract.load").withDescription("Updated")));
    Pipeline updated = patchEntity(pipeline.getId().toString(), pipeline);

    assertTrue(
        changedFieldNames(updated.getChangeDescription())
            .contains("tasks.\"extract.load\".description"));
  }

  private static List<String> changedFieldNames(ChangeDescription change) {
    return Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
        .flatMap(List::stream)
        .map(FieldChange::getName)
        .toList();
  }

  @Test
  void test_pipelineMultipleStatusUpdates(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_multi_status"));
    request.setService(service.getFullyQualifiedName());

    List<Task> tasks = Arrays.asList(new Task().withName("task1").withDescription("Task 1"));
    request.setTasks(tasks);

    Pipeline pipeline = createEntity(request);

    // Create task status for task1
    Status task1StatusSuccess =
        new Status().withName("task1").withExecutionStatus(StatusType.Successful);

    // Add first status (with taskStatus)
    PipelineStatus status1 =
        new PipelineStatus()
            .withExecutionStatus(StatusType.Successful)
            .withTimestamp(System.currentTimeMillis() - 3600000)
            .withTaskStatus(Arrays.asList(task1StatusSuccess));

    // addPipelineStatus expects FQN, not ID
    client.pipelines().addPipelineStatus(pipeline.getFullyQualifiedName(), status1);

    // Create task status for second update
    Status task1StatusFailed =
        new Status().withName("task1").withExecutionStatus(StatusType.Failed);

    // Add second status (with taskStatus)
    PipelineStatus status2 =
        new PipelineStatus()
            .withExecutionStatus(StatusType.Failed)
            .withTimestamp(System.currentTimeMillis())
            .withTaskStatus(Arrays.asList(task1StatusFailed));

    client.pipelines().addPipelineStatus(pipeline.getFullyQualifiedName(), status2);

    // Verify latest status
    Pipeline updatedPipeline =
        client.pipelines().get(pipeline.getId().toString(), "pipelineStatus");
    assertNotNull(updatedPipeline.getPipelineStatus());
  }

  @Test
  void test_pipelineSourceUrlValidation(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_url_validation"));
    request.setService(service.getFullyQualifiedName());
    request.setSourceUrl("http://localhost:8080/dag");

    Pipeline pipeline = createEntity(request);
    assertEquals("http://localhost:8080/dag", pipeline.getSourceUrl());

    // Update to HTTPS
    pipeline.setSourceUrl("https://airflow.example.com/dag");
    Pipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals("https://airflow.example.com/dag", updated.getSourceUrl());
  }

  @Test
  void test_pipelineCompleteWorkflow(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    // Create pipeline with all fields
    List<Task> tasks =
        Arrays.asList(
            new Task()
                .withName("extract")
                .withDescription("Extract data")
                .withDisplayName("Extract"),
            new Task()
                .withName("transform")
                .withDescription("Transform data")
                .withDisplayName("Transform")
                .withDownstreamTasks(List.of("extract")),
            new Task()
                .withName("load")
                .withDescription("Load data")
                .withDisplayName("Load")
                .withDownstreamTasks(List.of("transform")));

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("complete_pipeline"));
    request.setService(service.getFullyQualifiedName());
    request.setDescription("Complete ETL pipeline");
    request.setDisplayName("Complete ETL Pipeline");
    request.setSourceUrl("https://airflow.example.com/etl_pipeline");
    request.setScheduleInterval("0 0 * * *");
    request.setConcurrency(5);
    request.setTasks(tasks);

    Pipeline pipeline = createEntity(request);

    // Verify all fields
    assertNotNull(pipeline);
    assertEquals("Complete ETL pipeline", pipeline.getDescription());
    assertEquals("Complete ETL Pipeline", pipeline.getDisplayName());
    assertEquals("https://airflow.example.com/etl_pipeline", pipeline.getSourceUrl());
    assertEquals("0 0 * * *", pipeline.getScheduleInterval());
    assertEquals(Integer.valueOf(5), pipeline.getConcurrency());
    assertEquals(3, pipeline.getTasks().size());

    // Verify FQN
    String expectedFQN = service.getFullyQualifiedName() + "." + ns.prefix("complete_pipeline");
    assertEquals(expectedFQN, pipeline.getFullyQualifiedName());

    // Update pipeline
    pipeline.setDescription("Updated ETL pipeline");
    pipeline.setConcurrency(10);

    Pipeline updated = patchEntity(pipeline.getId().toString(), pipeline);
    assertEquals("Updated ETL pipeline", updated.getDescription());
    assertEquals(Integer.valueOf(10), updated.getConcurrency());

    // Delete and restore
    deleteEntity(pipeline.getId().toString());
    Pipeline deleted = getEntityIncludeDeleted(pipeline.getId().toString());
    assertTrue(deleted.getDeleted());

    restoreEntity(pipeline.getId().toString());
    Pipeline restored = getEntity(pipeline.getId().toString());
    assertFalse(restored.getDeleted());
  }

  @Test
  void test_pipelineTaskSourceUrl(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    List<Task> tasks =
        Arrays.asList(
            new Task()
                .withName("task1")
                .withDescription("Task 1")
                .withSourceUrl("http://localhost:8080/task1"),
            new Task()
                .withName("task2")
                .withDescription("Task 2")
                .withSourceUrl("http://localhost:8080/task2"));

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_task_urls"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(tasks);

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline.getTasks());
    assertEquals(2, pipeline.getTasks().size());
    assertEquals("http://localhost:8080/task1", pipeline.getTasks().get(0).getSourceUrl());
    assertEquals("http://localhost:8080/task2", pipeline.getTasks().get(1).getSourceUrl());
  }

  @Test
  void test_pipelineEmptyTaskList(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_empty_tasks"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(new java.util.ArrayList<>());

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline);
    assertTrue(pipeline.getTasks() == null || pipeline.getTasks().isEmpty());
  }

  @Test
  void test_pipelineTaskDisplayName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    List<Task> tasks =
        Arrays.asList(
            new Task()
                .withName("extract_task")
                .withDisplayName("Extract Data Task")
                .withDescription("Extract data from source"));

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_task_display"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(tasks);

    Pipeline pipeline = createEntity(request);
    assertEquals("Extract Data Task", pipeline.getTasks().get(0).getDisplayName());
    assertEquals("extract_task", pipeline.getTasks().get(0).getName());
  }

  @Test
  void put_bulkPipelineStatus_200_OK(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_bulk_status"));
    request.setService(service.getFullyQualifiedName());

    List<Task> tasks =
        Arrays.asList(
            new Task().withName("task1").withDescription("First task"),
            new Task().withName("task2").withDescription("Second task"));
    request.setTasks(tasks);

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline);

    Status t1Status = new Status().withName("task1").withExecutionStatus(StatusType.Successful);
    Status t2Status = new Status().withName("task2").withExecutionStatus(StatusType.Failed);
    List<Status> taskStatuses = Arrays.asList(t1Status, t2Status);

    long baseTime = System.currentTimeMillis() - 5 * 3600000;
    List<PipelineStatus> bulkStatuses = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      PipelineStatus ps =
          new PipelineStatus()
              .withExecutionStatus(StatusType.Successful)
              .withTimestamp(baseTime + i * 3600000)
              .withTaskStatus(taskStatuses);
      bulkStatuses.add(ps);
    }

    Pipeline putResponse =
        client.pipelines().addBulkPipelineStatus(pipeline.getFullyQualifiedName(), bulkStatuses);
    assertNotNull(putResponse);
    assertNotNull(putResponse.getPipelineStatus());
    assertEquals(
        bulkStatuses.get(4).getTimestamp(), putResponse.getPipelineStatus().getTimestamp());

    // Verify ALL 5 statuses were persisted as separate rows, not overwritten
    ListResponse<PipelineStatus> statusList =
        client
            .pipelines()
            .listPipelineStatuses(
                pipeline.getFullyQualifiedName(), baseTime - 1, baseTime + 5 * 3600000);
    assertEquals(5, statusList.getData().size(), "All 5 statuses should be persisted");
    for (PipelineStatus status : statusList.getData()) {
      assertNotNull(status.getTimestamp());
      assertEquals(StatusType.Successful, status.getExecutionStatus());
    }

    Pipeline fetched = client.pipelines().get(pipeline.getId().toString(), "pipelineStatus");
    assertNotNull(fetched.getPipelineStatus());
    assertEquals(bulkStatuses.get(4).getTimestamp(), fetched.getPipelineStatus().getTimestamp());

    PipelineStatus overlapStatus =
        new PipelineStatus()
            .withExecutionStatus(StatusType.Failed)
            .withTimestamp(bulkStatuses.get(4).getTimestamp())
            .withTaskStatus(taskStatuses);
    PipelineStatus newStatus =
        new PipelineStatus()
            .withExecutionStatus(StatusType.Failed)
            .withTimestamp(baseTime + 5 * 3600000)
            .withTaskStatus(taskStatuses);

    List<PipelineStatus> overlapStatuses = Arrays.asList(overlapStatus, newStatus);

    putResponse =
        client.pipelines().addBulkPipelineStatus(pipeline.getFullyQualifiedName(), overlapStatuses);
    assertNotNull(putResponse);
    assertEquals(newStatus.getTimestamp(), putResponse.getPipelineStatus().getTimestamp());
    assertEquals(StatusType.Failed, putResponse.getPipelineStatus().getExecutionStatus());

    // Verify overlap upserted (still 5 original + 1 new = 6 total, not 7)
    statusList =
        client
            .pipelines()
            .listPipelineStatuses(
                pipeline.getFullyQualifiedName(), baseTime - 1, baseTime + 6 * 3600000);
    assertEquals(
        6, statusList.getData().size(), "Should be 6: 5 original + 1 new, overlap upserted");
  }

  /**
   * A bulk status write emits one change event per written status, even when the events of one
   * request span several inserts.
   */
  @Test
  void put_bulkPipelineStatus_emitsOneChangeEventPerStatus_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_bulk_events"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(List.of(new Task().withName("task1").withDescription("Task 1")));
    Pipeline pipeline = createEntity(request);
    long since = System.currentTimeMillis();
    long baseTime = since - 3600000;
    List<PipelineStatus> statuses = new ArrayList<>();
    for (int run = 0; run < 150; run++) {
      statuses.add(successfulStatus(baseTime + run * 1000L));
    }

    client.pipelines().addBulkPipelineStatus(pipeline.getFullyQualifiedName(), statuses);

    List<Long> eventStatusTimestamps =
        pipelineUpdateEvents(client, pipeline.getId(), since).stream()
            .map(PipelineResourceIT::eventStatusTimestamp)
            .sorted()
            .toList();
    assertEquals(
        statuses.stream().map(PipelineStatus::getTimestamp).toList(), eventStatusTimestamps);
  }

  /**
   * An upgraded Airflow connector re-sends a failed run with its start and end times. The write is
   * stored and emits its event, but a failed-run alert does not notify again; a run that becomes
   * failed still does (ADR:2026-12-14-pipeline-alerts-notify-on-a-run-outcome-not-on-every-write).
   */
  @Test
  void put_pipelineStatus_failedRunGainingItsTimesDoesNotAlertAgain_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    Pipeline pipeline =
        createEntity(
            new CreatePipeline()
                .withName(ns.prefix("pipeline_alert_on_outcome"))
                .withService(service.getFullyQualifiedName())
                .withTasks(List.of(new Task().withName("task1"))));
    String fqn = pipeline.getFullyQualifiedName();
    long since = System.currentTimeMillis();
    long failedKey = since - Duration.ofHours(2).toMillis();
    long taskStart = since - Duration.ofMinutes(90).toMillis();
    long becomesFailedKey = since - Duration.ofHours(1).toMillis();
    long laterTaskStart = since - Duration.ofMinutes(30).toMillis();

    client.pipelines().addPipelineStatus(fqn, airflowRun(failedKey, StatusType.Failed, taskStart));
    client
        .pipelines()
        .addPipelineStatus(
            fqn,
            airflowRun(failedKey, StatusType.Failed, taskStart)
                .withStartTime(taskStart - 30_000L)
                .withEndTime(taskStart + 90_000L));
    client
        .pipelines()
        .addPipelineStatus(fqn, airflowRun(becomesFailedKey, StatusType.Pending, laterTaskStart));
    client
        .pipelines()
        .addPipelineStatus(fqn, airflowRun(becomesFailedKey, StatusType.Failed, laterTaskStart));

    // The server stores change events asynchronously, so the last one may land after its response.
    List<JsonNode> events =
        Awaitility.await("four change events for pipeline " + pipeline.getId())
            .pollInterval(Duration.ofMillis(200))
            .atMost(CHANGE_EVENTS_TIMEOUT)
            .until(() -> pipelineUpdateEvents(client, pipeline.getId(), since), e -> e.size() >= 4);
    Map<ChangeEvent, Set<UUID>> written = new LinkedHashMap<>();
    events.forEach(
        event ->
            written.put(
                JsonUtils.convertValue(event, ChangeEvent.class), Set.of(UUID.randomUUID())));
    assertEquals(4, written.size(), "every write is stored and emits its change event");

    List<Long> alerted =
        AlertMatching.getFilteredEvents(failedRunAlert(), written, null).keySet().stream()
            .map(event -> eventStatusTimestamp(JsonUtils.valueToTree(event)))
            .sorted()
            .toList();
    assertEquals(List.of(failedKey, becomesFailedKey), alerted);
  }

  private static EventSubscription failedRunAlert() {
    return new EventSubscription()
        .withId(UUID.randomUUID())
        .withAlertType(AlertType.OBSERVABILITY)
        .withFilteringRules(
            new FilteringRules()
                .withResources(List.of(Entity.PIPELINE))
                .withRules(List.of())
                .withActions(
                    List.of(
                        new EventFilterRule()
                            .withName("failedRun")
                            .withEffect(Effect.INCLUDE)
                            .withCondition("matchPipelineState({'Failed'})")
                            .withPrefixCondition(PrefixCondition.AND))));
  }

  /** Every pipeline update event about one pipeline since a time, read through the cursor. */
  private static List<JsonNode> pipelineUpdateEvents(
      OpenMetadataClient client, UUID pipelineId, long since) {
    String window =
        "/v1/events?entityUpdated=pipeline&limit=1000&timestamp=%d&endTs=%d"
            .formatted(since, System.currentTimeMillis());
    List<JsonNode> events = new ArrayList<>();
    String after = null;
    do {
      String path =
          after == null
              ? window
              : window + "&after=" + URLEncoder.encode(after, StandardCharsets.UTF_8);
      JsonNode page =
          JsonUtils.readTree(client.getHttpClient().executeForString(HttpMethod.GET, path, null));
      page.path("data").forEach(events::add);
      after = page.path("paging").path("after").textValue();
    } while (after != null);
    return events.stream()
        .filter(event -> pipelineId.toString().equals(event.path("entityId").asText()))
        .toList();
  }

  private static long eventStatusTimestamp(JsonNode event) {
    JsonNode entity = event.path("entity");
    JsonNode pipeline = entity.isTextual() ? JsonUtils.readTree(entity.asText()) : entity;
    return pipeline.path("pipelineStatus").path("timestamp").asLong();
  }

  @Test
  void put_bulkPipelineStatus_invalidTask_4xx(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_bulk_invalid"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(Arrays.asList(new Task().withName("task1").withDescription("Task 1")));

    Pipeline pipeline = createEntity(request);

    Status invalidTaskStatus =
        new Status().withName("nonExistentTask").withExecutionStatus(StatusType.Failed);

    PipelineStatus ps =
        new PipelineStatus()
            .withExecutionStatus(StatusType.Failed)
            .withTimestamp(System.currentTimeMillis())
            .withTaskStatus(Arrays.asList(invalidTaskStatus));

    assertThrows(
        Exception.class,
        () ->
            client
                .pipelines()
                .addBulkPipelineStatus(pipeline.getFullyQualifiedName(), Arrays.asList(ps)));
  }

  /**
   * The status list always pages: without a limit it answers one default page, a limit above the
   * maximum is refused, and 0 returns only the total. A whole range is read through the cursor.
   */
  @Test
  void list_pipelineStatuses_pagedByDefault_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_status_pages"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(List.of(new Task().withName("task1").withDescription("Task 1")));
    String fqn = createEntity(request).getFullyQualifiedName();
    long baseTime = System.currentTimeMillis() - 3600000;
    List<PipelineStatus> statuses =
        LongStream.range(0, 12).mapToObj(run -> successfulStatus(baseTime + run * 1000)).toList();
    client.pipelines().addBulkPipelineStatus(fqn, statuses);
    long startTs = baseTime - 1;
    long endTs = baseTime + 12000;

    ResultList<PipelineStatus> firstPage = listPipelineStatuses(client, fqn, startTs, endTs, "");
    assertEquals(10, firstPage.getData().size());
    assertEquals(12, firstPage.getPaging().getTotal());
    assertEquals(baseTime + 11000, firstPage.getData().getFirst().getTimestamp());
    String after = encodeQueryValue(firstPage.getPaging().getAfter());
    assertEquals(
        List.of(baseTime + 1000, baseTime),
        listPipelineStatuses(client, fqn, startTs, endTs, "&after=" + after).getData().stream()
            .map(PipelineStatus::getTimestamp)
            .toList());

    // Previous from the last page reads the middle page back, as the Executions tab pages; the
    // first page offers no Previous and the last no Next.
    ResultList<PipelineStatus> first =
        listPipelineStatuses(client, fqn, startTs, endTs, "&limit=4");
    assertNull(first.getPaging().getBefore());
    assertNotNull(first.getPaging().getAfter(), "the first page offers Next");
    ResultList<PipelineStatus> middle =
        listPipelineStatuses(
            client,
            fqn,
            startTs,
            endTs,
            "&limit=4&after=" + encodeQueryValue(first.getPaging().getAfter()));
    assertNotNull(middle.getPaging().getBefore(), "the middle page offers Previous");
    assertNotNull(middle.getPaging().getAfter(), "the middle page offers Next");
    ResultList<PipelineStatus> last =
        listPipelineStatuses(
            client,
            fqn,
            startTs,
            endTs,
            "&limit=4&after=" + encodeQueryValue(middle.getPaging().getAfter()));
    assertEquals(
        List.of(baseTime + 3000, baseTime + 2000, baseTime + 1000, baseTime), timestamps(last));
    assertNull(last.getPaging().getAfter());
    assertNotNull(last.getPaging().getBefore(), "the last page offers Previous");
    assertEquals(
        List.of(baseTime + 7000, baseTime + 6000, baseTime + 5000, baseTime + 4000),
        timestamps(middle));
    assertEquals(
        timestamps(middle),
        timestamps(
            listPipelineStatuses(
                client,
                fqn,
                startTs,
                endTs,
                "&limit=4&before=" + encodeQueryValue(last.getPaging().getBefore()))));

    ResultList<PipelineStatus> totalOnly =
        listPipelineStatuses(client, fqn, startTs, endTs, "&limit=0");
    assertTrue(totalOnly.getData().isEmpty());
    assertEquals(12, totalOnly.getPaging().getTotal());

    InvalidRequestException tooLarge =
        assertThrows(
            InvalidRequestException.class,
            () -> listPipelineStatuses(client, fqn, startTs, endTs, "&limit=1001"));
    assertEquals(400, tooLarge.getStatusCode());
    assertTrue(
        tooLarge.getResponseBody().contains("must be less than or equal to 1000"),
        tooLarge.getResponseBody());

    ListResponse<PipelineStatus> allStatuses =
        client.pipelines().listPipelineStatuses(fqn, startTs, endTs);
    assertEquals(12, allStatuses.getData().size());
    List<Long> actualTimestamps = new ArrayList<>();
    for (PipelineStatus status : allStatuses.getData()) {
      assertEquals(StatusType.Successful, status.getExecutionStatus());
      actualTimestamps.add(status.getTimestamp());
    }
    assertEquals(baseTime + 11000, actualTimestamps.getFirst());
    assertEquals(baseTime, actualTimestamps.getLast());
  }

  /**
   * A status push loads the pipeline without its relationship fields, so it must refresh only the
   * status in search. The bulk endpoint used to rebuild the whole document from that bare entity,
   * blanking owners, domains, tags and certification until the next reindex (#34044).
   */
  @Test
  void put_pipelineStatus_keepsRelationshipsInSearchDoc(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Pipeline pipeline = createPipelineWithRelationships(ns);
    awaitPipelineSearchDoc(pipeline.getId(), this::assertRelationshipsIndexed);

    long baseTime = System.currentTimeMillis() - 3600000;
    PipelineStatus bulkLatest = successfulStatus(baseTime + 60000);
    client
        .pipelines()
        .addBulkPipelineStatus(
            pipeline.getFullyQualifiedName(), List.of(successfulStatus(baseTime), bulkLatest));
    awaitStatusIndexedWithRelationships(pipeline.getId(), bulkLatest);

    PipelineStatus single = successfulStatus(baseTime + 120000);
    client.pipelines().addPipelineStatus(pipeline.getFullyQualifiedName(), single);
    awaitStatusIndexedWithRelationships(pipeline.getId(), single);
  }

  private Pipeline createPipelineWithRelationships(TestNamespace ns) {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    CreatePipeline request =
        new CreatePipeline()
            .withName(ns.prefix("pipeline_status_search_doc"))
            .withService(service.getFullyQualifiedName())
            .withOwners(List.of(testUser1Ref()))
            .withDomains(List.of(testDomain().getFullyQualifiedName()))
            .withTags(List.of(personalDataTagLabel(), glossaryTermLabel()));
    Pipeline pipeline = createEntity(request);
    pipeline.setCertification(
        new AssetCertification()
            .withTagLabel(
                new TagLabel()
                    .withTagFQN(CERTIFICATION_GOLD)
                    .withSource(TagLabel.TagSource.CLASSIFICATION)
                    .withLabelType(TagLabel.LabelType.MANUAL)));
    return patchEntity(pipeline.getId().toString(), pipeline);
  }

  /** A task status keeps a run with a task in that status and narrows its tasks to those. */
  @Test
  void list_pipelineStatuses_byTaskStatus_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_task_status_filter"));
    request.setService(service.getFullyQualifiedName());
    request.setTasks(List.of(new Task().withName("extract"), new Task().withName("load")));
    String fqn = createEntity(request).getFullyQualifiedName();
    long baseTime = System.currentTimeMillis() - 3600000;
    client
        .pipelines()
        .addBulkPipelineStatus(
            fqn,
            List.of(
                taskRun(baseTime, StatusType.Successful, StatusType.Failed),
                taskRun(baseTime + 1000, StatusType.Successful, StatusType.Successful),
                taskRun(baseTime + 2000, StatusType.Skipped, StatusType.Successful)));
    long startTs = baseTime - 1;
    long endTs = baseTime + 3000;

    ResultList<PipelineStatus> failed =
        listPipelineStatuses(client, fqn, startTs, endTs, "&taskStatus=Failed");
    assertEquals(1, failed.getPaging().getTotal());
    assertEquals(baseTime, failed.getData().getFirst().getTimestamp());
    assertEquals(
        List.of("load"),
        failed.getData().getFirst().getTaskStatus().stream().map(Status::getName).toList());
    assertEquals(
        List.of(baseTime + 2000, baseTime),
        listPipelineStatuses(client, fqn, startTs, endTs, "&taskStatus=Failed,Skipped")
            .getData()
            .stream()
            .map(PipelineStatus::getTimestamp)
            .toList());
    assertEquals(
        0,
        listPipelineStatuses(client, fqn, startTs, endTs, "&taskStatus=Failed&search=extract")
            .getPaging()
            .getTotal());
  }

  private static PipelineStatus taskRun(
      long timestamp, StatusType extractStatus, StatusType loadStatus) {
    return successfulStatus(timestamp)
        .withTaskStatus(
            List.of(
                new Status().withName("extract").withExecutionStatus(extractStatus),
                new Status().withName("load").withExecutionStatus(loadStatus)));
  }

  private static PipelineStatus successfulStatus(long timestamp) {
    return new PipelineStatus().withExecutionStatus(StatusType.Successful).withTimestamp(timestamp);
  }

  private void awaitStatusIndexedWithRelationships(UUID pipelineId, PipelineStatus status) {
    awaitPipelineSearchDoc(
        pipelineId,
        doc -> {
          assertEquals(
              status.getTimestamp(), doc.path("pipelineStatus").path("timestamp").asLong());
          assertRelationshipsIndexed(doc);
        });
  }

  private void awaitPipelineSearchDoc(UUID pipelineId, Consumer<JsonNode> assertion) {
    String docPath = "/v1/search/get/" + getSearchIndex() + "/doc/" + pipelineId;
    Awaitility.await("pipeline " + pipelineId + " search doc")
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () ->
                assertion.accept(
                    JsonUtils.readTree(
                        SdkClients.adminClient()
                            .getHttpClient()
                            .executeForString(HttpMethod.GET, docPath, null))));
  }

  private void assertRelationshipsIndexed(JsonNode doc) {
    Set<String> tagFqns = new HashSet<>();
    doc.path("tags").forEach(tag -> tagFqns.add(tag.path("tagFQN").asText()));
    assertAll(
        () ->
            assertEquals(
                testUser1Ref().getId().toString(), doc.path("owners").path(0).path("id").asText()),
        () -> assertEquals(testUser1Ref().getName(), doc.path("ownerName").path(0).asText()),
        () ->
            assertEquals(
                testDomain().getFullyQualifiedName(),
                doc.path("domains").path(0).path("fullyQualifiedName").asText()),
        () ->
            assertTrue(
                tagFqns.containsAll(
                    Set.of(personalDataTagLabel().getTagFQN(), glossaryTermLabel().getTagFQN())),
                "indexed tags: " + tagFqns),
        () ->
            assertEquals(
                CERTIFICATION_GOLD,
                doc.path("certification").path("tagLabel").path("tagFQN").asText()));
  }

  @Test
  void test_pipelineStatusWithTaskTiming_200_OK(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("pipeline_with_timing"));
    request.setService(service.getFullyQualifiedName());

    List<Task> tasks = Arrays.asList(new Task().withName("task1").withDescription("Task 1"));
    request.setTasks(tasks);

    Pipeline pipeline = createEntity(request);
    assertNotNull(pipeline);

    // Create status with task timing data
    long startTime = System.currentTimeMillis();
    long endTime = startTime + 600000; // 10 minutes duration

    Status taskStatus =
        new Status()
            .withName("task1")
            .withExecutionStatus(StatusType.Successful)
            .withStartTime(startTime)
            .withEndTime(endTime);

    PipelineStatus pipelineStatus =
        new PipelineStatus()
            .withExecutionStatus(StatusType.Successful)
            .withTimestamp(endTime)
            .withEndTime(endTime)
            .withTaskStatus(Arrays.asList(taskStatus));

    // Add status
    client.pipelines().addPipelineStatus(pipeline.getFullyQualifiedName(), pipelineStatus);

    // Verify status was stored with timing data
    Pipeline updatedPipeline =
        client.pipelines().get(pipeline.getId().toString(), "pipelineStatus");

    assertNotNull(updatedPipeline.getPipelineStatus());
    assertNotNull(updatedPipeline.getPipelineStatus().getTaskStatus());
    assertEquals(1, updatedPipeline.getPipelineStatus().getTaskStatus().size());

    Status retrievedTask = updatedPipeline.getPipelineStatus().getTaskStatus().get(0);
    assertNotNull(retrievedTask.getStartTime());
    assertNotNull(retrievedTask.getEndTime());
    assertEquals(startTime, retrievedTask.getStartTime());
    assertEquals(endTime, retrievedTask.getEndTime());
  }

  @Test
  void put_pipelineStatusReindexesDownstreamLineage_200_OK(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    PipelineService pipelineService = PipelineServiceTestFactory.createAirflow(ns);
    CreatePipeline createPipeline = new CreatePipeline();
    createPipeline.setName(ns.prefix("pipeline_lineage_reindex"));
    createPipeline.setService(pipelineService.getFullyQualifiedName());
    createPipeline.setTasks(Arrays.asList(new Task().withName("task1").withDescription("Task 1")));
    Pipeline pipeline = createEntity(createPipeline);

    DatabaseService dbService = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, dbService);
    CreateTable createTable = new CreateTable();
    createTable.setName(ns.prefix("downstream_table"));
    createTable.setDatabaseSchema(schema.getFullyQualifiedName());
    createTable.setColumns(
        List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)));
    Table table = client.tables().create(createTable);

    AddLineage addLineage =
        new AddLineage()
            .withEdge(
                new EntitiesEdge()
                    .withFromEntity(pipeline.getEntityReference())
                    .withToEntity(table.getEntityReference()));
    client.lineage().addLineage(addLineage);

    Status taskStatus = new Status().withName("task1").withExecutionStatus(StatusType.Successful);
    PipelineStatus pipelineStatus =
        new PipelineStatus()
            .withExecutionStatus(StatusType.Successful)
            .withTimestamp(System.currentTimeMillis())
            .withTaskStatus(Arrays.asList(taskStatus));

    client.pipelines().addPipelineStatus(pipeline.getFullyQualifiedName(), pipelineStatus);

    Pipeline updatedPipeline =
        client.pipelines().get(pipeline.getId().toString(), "pipelineStatus");
    assertNotNull(updatedPipeline.getPipelineStatus());
    assertEquals(StatusType.Successful, updatedPipeline.getPipelineStatus().getExecutionStatus());
    assertEquals(pipelineStatus.getTimestamp(), updatedPipeline.getPipelineStatus().getTimestamp());
  }

  /**
   * A table observed by pipeline {@code dag_10} belongs to it alone: not to {@code dag_1}, whose FQN
   * prefixes it, nor to {@code DAG_10}, which differs only in case. {@code dag_10} also gets nothing
   * from {@code dagx10}: a {@code LIKE} on its key reads {@code _} as any character and matched it.
   */
  @Test
  void get_pipelineObservability_matchesTheExactPipeline_200_OK(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    final String baseName = ns.prefix("observed");
    final Pipeline observed = createPipelineNamed(service, baseName + "_dag_10");
    final Pipeline prefixNamesake = createPipelineNamed(service, baseName + "_dag_1");
    final Pipeline caseVariant = createPipelineNamed(service, baseName + "_DAG_10");
    final Pipeline wildcardNamesake = createPipelineNamed(service, baseName + "_dagx10");
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    final Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    final Table wildcardTable =
        TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "wildcard_table");
    client
        .tables()
        .addPipelineObservability(
            table.getId(),
            List.of(new PipelineObservability().withPipeline(observed.getEntityReference())));
    client
        .tables()
        .addPipelineObservability(
            wildcardTable.getId(),
            List.of(
                new PipelineObservability().withPipeline(wildcardNamesake.getEntityReference())));

    final Map<String, Integer> impactedAssetsByPipeline =
        listPipelineSummaries(client, service.getName(), baseName, 10, null).getData().stream()
            .collect(
                toMap(PipelineSummary::getPipelineName, PipelineSummary::getImpactedAssetsCount));

    assertAll(
        () ->
            assertEquals(
                Map.of(
                    observed.getName(), 1,
                    prefixNamesake.getName(), 0,
                    caseVariant.getName(), 0,
                    wildcardNamesake.getName(), 1),
                impactedAssetsByPipeline),
        () -> assertEquals(List.of(table.getId()), observedTableIds(client, observed)),
        () -> assertEquals(List.of(), observedTableIds(client, prefixNamesake)),
        () -> assertEquals(List.of(), observedTableIds(client, caseVariant)),
        () ->
            assertEquals(
                List.of(wildcardTable.getId()), observedTableIds(client, wildcardNamesake)));
  }

  @Test
  void listPipelineSummaries_groupsSharedTablesAcrossExtensionPages(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    final String baseName = ns.prefix("shared");
    final Pipeline first = createPipelineNamed(service, baseName + "_a");
    final Pipeline second = createPipelineNamed(service, baseName + "_b");
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    final Table shared = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    final Table other =
        TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "other");
    final PipelineObservability observation =
        new PipelineObservability().withPipeline(first.getEntityReference());
    client
        .tables()
        .addPipelineObservability(
            shared.getId(),
            List.of(
                observation,
                new PipelineObservability().withPipeline(second.getEntityReference())));
    client.tables().addPipelineObservability(other.getId(), List.of(observation));

    final var summaries =
        listPipelineSummaries(client, service.getName(), baseName, 10, null).getData().stream()
            .collect(toMap(PipelineSummary::getPipelineName, PipelineSummary::getImpactedAssets));
    assertEquals(
        Set.of(shared.getFullyQualifiedName(), other.getFullyQualifiedName()),
        Set.copyOf(summaries.get(first.getName())));
    assertEquals(List.of(shared.getFullyQualifiedName()), summaries.get(second.getName()));

    final var dao = Entity.getCollectionDAO().entityExtensionDAO();
    final List<String> keys =
        List.of(first, second).stream()
            .map(
                p ->
                    TableRepository.TABLE_PIPELINE_OBSERVABILITY_EXTENSION
                        + "."
                        + p.getFullyQualifiedName())
            .toList();
    final var page = dao.listExtensionKeys(keys, "", "", 1);
    assertEquals(1, page.size());
    final var cursor = page.getFirst();
    final var rest = dao.listExtensionKeys(keys, cursor.extension(), cursor.id().toString(), 2);
    assertEquals(2, rest.size());
    assertEquals(keys.getFirst(), rest.getFirst().extension());
    assertEquals(Set.of(shared.getId(), other.getId()), Set.of(cursor.id(), rest.getFirst().id()));
    assertEquals(keys.getLast(), rest.getLast().extension());
    assertEquals(shared.getId(), rest.getLast().id());
  }

  private static List<UUID> observedTableIds(
      final OpenMetadataClient client, final Pipeline pipeline) {
    final String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/pipelines/name/"
                    + URLEncoder.encode(pipeline.getFullyQualifiedName(), StandardCharsets.UTF_8)
                    + "/observability",
                null);
    return JsonUtils.readValue(response, PipelineObservabilityResponse.class)
        .getTableObservabilityData()
        .stream()
        .map(TableObservabilityData::getTableId)
        .toList();
  }

  // ===================================================================
  // BULK API SUPPORT
  // ===================================================================

  @Override
  protected BulkOperationResult executeBulkCreate(List<CreatePipeline> createRequests) {
    return SdkClients.adminClient().pipelines().bulkCreateOrUpdate(createRequests);
  }

  @Override
  protected BulkOperationResult executeBulkCreateAsync(List<CreatePipeline> createRequests) {
    return SdkClients.adminClient().pipelines().bulkCreateOrUpdateAsync(createRequests);
  }

  private ResultList<PipelineSummary> listPipelineSummaries(
      OpenMetadataClient client, String service, String search, int limit, String after) {
    return listPipelineSummaries(client, service, search, limit, null, after);
  }

  private ResultList<PipelineSummary> listPipelineSummaries(
      OpenMetadataClient client,
      String service,
      String search,
      int limit,
      String before,
      String after) {
    final String beforeParam = before == null ? "" : "&before=" + encodeQueryValue(before);
    final String afterParam = after == null ? "" : "&after=" + encodeQueryValue(after);
    return listPipelineSummaries(
        client, service, search, "&limit=" + limit + beforeParam + afterParam);
  }

  private ResultList<PipelineSummary> listPipelineSummaries(
      OpenMetadataClient client, String service, String search, String extraParams) {
    final String path =
        "/v1/pipelines/summary?service="
            + encodeQueryValue(service)
            + "&search="
            + encodeQueryValue(search)
            + extraParams;
    final String response = client.getHttpClient().executeForString(HttpMethod.GET, path, null);
    return JsonUtils.readValue(response, new TypeReference<ResultList<PipelineSummary>>() {});
  }

  private String createMetricsPipelineService(final TestNamespace ns) {
    final PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    createEntity(
        new CreatePipeline()
            .withName(ns.prefix("pipeline_metrics"))
            .withService(service.getFullyQualifiedName()));
    return service.getName();
  }

  private PipelineMetrics getPipelineMetrics(
      final OpenMetadataClient client, final String serviceName) {
    final String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                PIPELINE_METRICS_PATH + "?service=" + encodeQueryValue(serviceName),
                null);
    return JsonUtils.readValue(response, PipelineMetrics.class);
  }

  private static Arguments principal(
      final String name, final Function<TestNamespace, OpenMetadataClient> client) {
    return Arguments.of(Named.of(name, client));
  }

  private static OpenMetadataClient clientWithRole(final TestNamespace ns, final String roleName) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Role role = admin.roles().getByName(roleName);
    final String name = ns.shortPrefix(roleName.toLowerCase(Locale.ROOT));
    final String email = name + "@test.openmetadata.org";
    ns.trackRoot(
        Entity.USER,
        admin
            .users()
            .create(
                new CreateUser().withName(name).withEmail(email).withRoles(List.of(role.getId()))));
    return SdkClients.createClient(name, email, new String[] {});
  }

  private ResultList<PipelineStatus> listPipelineStatuses(
      OpenMetadataClient client, String fqn, long startTs, long endTs, String query) {
    String path =
        "/v1/pipelines/%s/status?startTs=%d&endTs=%d%s"
            .formatted(encodeQueryValue(fqn), startTs, endTs, query);
    String response = client.getHttpClient().executeForString(HttpMethod.GET, path, null);
    return JsonUtils.readValue(response, new TypeReference<ResultList<PipelineStatus>>() {});
  }

  private static List<Long> timestamps(ResultList<PipelineStatus> page) {
    return page.getData().stream().map(PipelineStatus::getTimestamp).toList();
  }

  private String encodeQueryValue(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  @Override
  protected CreatePipeline createInvalidRequestForBulk(TestNamespace ns) {
    CreatePipeline request = new CreatePipeline();
    request.setName(ns.prefix("invalid_pipeline"));
    return request;
  }

  @Test
  void patch_rejectedRenameKeepsTaskFqns(TestNamespace ns) {
    Pipeline created =
        createEntity(
            createMinimalRequest(ns)
                .withTasks(List.of(new Task().withName("task1"), new Task().withName("task2"))));
    Pipeline patch = getEntity(created.getId().toString());
    patch.setName(created.getName() + "_renamed");

    Pipeline updated = patchEntity(created.getId().toString(), patch);

    String fqn = created.getFullyQualifiedName();
    List<String> taskFqns = updated.getTasks().stream().map(Task::getFullyQualifiedName).toList();
    assertEquals(fqn, updated.getFullyQualifiedName());
    assertEquals(2, taskFqns.size());
    assertTrue(taskFqns.stream().allMatch(f -> f.startsWith(fqn + ".")), taskFqns::toString);
  }
}
