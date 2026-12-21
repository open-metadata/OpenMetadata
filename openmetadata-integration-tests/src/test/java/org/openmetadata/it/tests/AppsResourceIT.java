/*
 *  Copyright 2021 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.openmetadata.service.apps.scheduler.AppScheduler.APPS_JOB_GROUP;
import static org.openmetadata.service.apps.scheduler.AppScheduler.ON_DEMAND_JOB;
import static org.openmetadata.service.apps.scheduler.OmAppJobListener.TRIGGER_TYPE_KEY;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;
import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getTriggerWorkflowId;
import static org.openmetadata.service.jdbi3.AppRepository.APP_BOT_IMPERSONATION_ROLE;
import static org.openmetadata.service.jdbi3.AppRepository.APP_BOT_ROLE;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.Response;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.flowable.engine.ProcessEngines;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.engine.runtime.ProcessInstanceQuery;
import org.flowable.job.service.impl.asyncexecutor.AsyncExecutor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.configuration.pipelineServiceClient.PipelineServiceClientConfiguration;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.services.ingestionPipelines.CreateIngestionPipeline;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppMarketPlaceDefinition;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.app.AppSchedule;
import org.openmetadata.schema.entity.app.AppType;
import org.openmetadata.schema.entity.app.CreateApp;
import org.openmetadata.schema.entity.app.CreateAppMarketPlaceDefinitionReq;
import org.openmetadata.schema.entity.app.NativeAppPermission;
import org.openmetadata.schema.entity.app.ScheduleTimeline;
import org.openmetadata.schema.entity.app.ScheduleType;
import org.openmetadata.schema.entity.app.ScheduledExecutionContext;
import org.openmetadata.schema.entity.applications.configuration.internal.AppAnalyticsConfig;
import org.openmetadata.schema.entity.applications.configuration.internal.BackfillConfiguration;
import org.openmetadata.schema.entity.applications.configuration.internal.CostAnalysisConfig;
import org.openmetadata.schema.entity.applications.configuration.internal.DataAssetsConfig;
import org.openmetadata.schema.entity.applications.configuration.internal.DataInsightsAppConfig;
import org.openmetadata.schema.entity.applications.configuration.internal.ModuleConfiguration;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.system.IndexingError;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.Apps;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.ApplicationContext;
import org.openmetadata.service.apps.bundles.autoPilot.AutoPilotApp;
import org.openmetadata.service.apps.bundles.insights.DataInsightsApp;
import org.openmetadata.service.apps.scheduler.AppScheduler;
import org.openmetadata.service.clients.pipeline.PipelineServiceClientFactory;
import org.openmetadata.service.clients.pipeline.noop.NoopClient;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.search.SearchRepository;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.TriggerBuilder;
import org.quartz.impl.JobExecutionContextImpl;
import org.quartz.spi.OperableTrigger;
import org.quartz.spi.TriggerFiredBundle;

/**
 * Integration tests for Apps API.
 *
 * <p>Tests the Apps fluent API for retrieving and managing applications. Apps in OpenMetadata are
 * built-in system applications like SearchIndexApplication and DataInsightsApplication.
 *
 * <p>Migrated from: org.openmetadata.service.resources.apps.AppsResourceTest
 *
 * <p>Test isolation: Uses TestNamespace extension for test isolation. Runs in SAME_THREAD mode
 * because multiple tests trigger SearchIndexingApplication which is a shared resource.
 */
@Execution(ExecutionMode.SAME_THREAD)
@Isolated
@ExtendWith(TestNamespaceExtension.class)
public class AppsResourceIT {

  @BeforeAll
  static void setup() {
    Apps.setDefaultClient(SdkClients.adminClient());
  }

  @AfterAll
  static void waitForTriggeredAppsToFinish() {
    awaitAppIdle("SearchIndexingApplication");
  }

  @Test
  void dataInsights_scheduledRunIgnoresIncompleteBackfill(TestNamespace ns) {
    RecordingDataInsightsApp app =
        runDataInsights(
            ns, ScheduleTimeline.DAILY.value(), new BackfillConfiguration().withEnabled(true));

    assertEquals(AppRunRecord.Status.COMPLETED, app.reported.getStatus());
    assertNull(app.reported.getFailureContext());
    assertTrue(app.getBackfill().isEmpty());
  }

  @Test
  void dataInsights_manualRunReportsIncompleteBackfillAsFailed(TestNamespace ns) {
    RecordingDataInsightsApp app =
        runDataInsights(ns, ON_DEMAND_JOB, new BackfillConfiguration().withEnabled(true));

    assertEquals(AppRunRecord.Status.FAILED, app.reported.getStatus());
    IndexingError failure =
        (IndexingError) app.reported.getFailureContext().getAdditionalProperties().get("failure");
    assertTrue(failure.getMessage().contains("Backfill requires both startDate and endDate"));
  }

  @Test
  void dataInsights_manualRunUsesValidBackfill(TestNamespace ns) {
    String date = LocalDate.now(ZoneOffset.UTC).toString();
    RecordingDataInsightsApp app =
        runDataInsights(
            ns,
            ON_DEMAND_JOB,
            new BackfillConfiguration().withEnabled(true).withStartDate(date).withEndDate(date));

    assertEquals(AppRunRecord.Status.COMPLETED, app.reported.getStatus());
    assertNull(app.reported.getFailureContext());
    assertEquals(new DataInsightsApp.Backfill(date, date), app.getBackfill().orElseThrow());
  }

  @Test
  void dataInsights_manualRunIgnoresDisabledBackfill(TestNamespace ns) {
    RecordingDataInsightsApp app =
        runDataInsights(ns, ON_DEMAND_JOB, new BackfillConfiguration().withEnabled(false));

    assertEquals(AppRunRecord.Status.COMPLETED, app.reported.getStatus());
    assertNull(app.reported.getFailureContext());
    assertTrue(app.getBackfill().isEmpty());
  }

  private RecordingDataInsightsApp runDataInsights(
      TestNamespace ns, String runType, BackfillConfiguration backfill) {
    DataInsightsAppConfig config =
        new DataInsightsAppConfig()
            .withBackfillConfiguration(backfill)
            .withModuleConfiguration(
                new ModuleConfiguration()
                    .withDataAssets(new DataAssetsConfig().withEnabled(false))
                    .withAppAnalytics(new AppAnalyticsConfig().withEnabled(false))
                    .withCostAnalysis(new CostAnalysisConfig().withEnabled(false)));
    RecordingDataInsightsApp application = new RecordingDataInsightsApp();
    JobExecutionContext context = dataInsightsContext(ns, runType, application);
    try {
      application.init(
          new App()
              .withName(ns.shortPrefix("di_backfill"))
              .withAppConfiguration(JsonUtils.getMap(config)));
      assertTrue(application.getBackfill().isEmpty());
      application.startApp(context);
      assertNotNull(application.reported, "the run must publish its final status");
      return application;
    } finally {
      application.uninstall();
    }
  }

  private JobExecutionContext dataInsightsContext(
      TestNamespace ns, String runType, DataInsightsApp application) {
    JobDetail jobDetail =
        JobBuilder.newJob(DataInsightsApp.class).usingJobData(TRIGGER_TYPE_KEY, runType).build();
    OperableTrigger trigger =
        (OperableTrigger) TriggerBuilder.newTrigger().forJob(jobDetail).startNow().build();
    trigger.setFireInstanceId(ns.shortPrefix("di_backfill_run"));
    Date now = new Date();
    TriggerFiredBundle bundle =
        new TriggerFiredBundle(jobDetail, trigger, null, false, now, now, null, null);
    return new JobExecutionContextImpl(null, bundle, application);
  }

  private static class RecordingDataInsightsApp extends DataInsightsApp {
    private final AppRunRecord record = new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING);
    private AppRunRecord reported;

    private RecordingDataInsightsApp() {
      super(Entity.getCollectionDAO(), Entity.getSearchRepository());
    }

    @Override
    protected AppRunRecord getJobRecord(JobExecutionContext context) {
      return record;
    }

    @Override
    protected void pushAppStatusUpdates(
        JobExecutionContext context, AppRunRecord appRecord, boolean update) {
      reported = appRecord;
    }
  }

  private static void waitForAppJobCompletion(String appName) {
    try {
      awaitAppIdle(appName);
    } catch (org.awaitility.core.ConditionTimeoutException e) {
      // Best-effort wait before triggering — the app may still be finishing work from another test,
      // and the subsequent trigger loop handles "already running" (409) with its own retry.
    }
  }

  private static void awaitAppIdle(String appName) {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    // AppRunRecord.status is a lowercase enum (see appRunRecord.json: started, running,
    // completed, failed, success, activeError, stopped, ...). Comparing with case-insensitive
    // matchers — using uppercase here matches none of the real values and silently makes the
    // wait a no-op. 5-minute ceiling covers an in-flight reindex from another test class
    // (e.g. SearchIndexingFieldsParityIT triggers an "all entities" reindex that can take
    // minutes); a 30s ceiling fell through and let the trigger Awaitility below hit its own
    // 2-minute "already running" wall.
    Awaitility.await("Wait for app job completion: " + appName)
        .atMost(Duration.ofMinutes(5))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(() -> isAppIdle(httpClient, appName));
  }

  private static Long readLatestRunStartTime(HttpClient httpClient, String appName) {
    Long startTime = null;
    try {
      AppRunRecord latestRun =
          httpClient.execute(
              HttpMethod.GET,
              "/v1/apps/name/" + appName + "/runs/latest",
              null,
              AppRunRecord.class);
      if (latestRun != null) {
        startTime = latestRun.getStartTime();
      }
    } catch (Exception ignored) {
      // No prior run record exists yet.
    }
    return startTime;
  }

  private static boolean isAppIdle(HttpClient httpClient, String appName) throws Exception {
    AppRunRecord latestRun =
        httpClient.execute(
            HttpMethod.GET, "/v1/apps/name/" + appName + "/runs/latest", null, AppRunRecord.class);
    boolean runTerminal =
        latestRun == null
            || latestRun.getStatus() == null
            || (!"running".equalsIgnoreCase(latestRun.getStatus().value())
                && !"started".equalsIgnoreCase(latestRun.getStatus().value()));
    boolean idle = runTerminal;
    if (idle && "SearchIndexingApplication".equals(appName)) {
      // Distributed search reindex can still hold SEARCH_REINDEX_LOCK or an active job row right
      // after triggering or before final lock release, which breaks subsequent isolated tests such
      // as SearchReindexOrphanSweepIT if this class exits early.
      var dao = Entity.getCollectionDAO();
      var lockInfo = dao.searchReindexLockDAO().getLockInfo("SEARCH_REINDEX_LOCK");
      boolean lockFree = lockInfo == null || lockInfo.isExpired();
      boolean noActiveJobs =
          dao.searchIndexJobDAO()
              .findByStatuses(List.of("INITIALIZING", "READY", "RUNNING", "STOPPING"))
              .isEmpty();
      idle = lockFree && noActiveJobs;
    }
    return idle;
  }

  /** The app shell lists the installed apps on every page load (`GET /apps/installed`). */
  @Test
  void test_listInstalledApps_200(TestNamespace ns) throws Exception {
    JsonNode installed =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.GET, "/v1/apps/installed", null, JsonNode.class);

    List<String> names = new ArrayList<>();
    installed.forEach(ref -> names.add(ref.path("name").asText()));
    assertTrue(
        names.containsAll(List.of("SearchIndexingApplication", "DataInsightsApplication")),
        "the installed list should hold the seeded apps, got " + names);
  }

  @Test
  void test_getAppByName_searchIndexApp(TestNamespace ns) {
    String appName = "SearchIndexingApplication";

    App app = Apps.getByName(appName);

    assertNotNull(app, "SearchIndexingApplication should exist");
    assertEquals(appName, app.getName(), "App name should match");
    assertNotNull(app.getId(), "App should have an ID");
    assertNotNull(app.getFullyQualifiedName(), "App should have an FQN");
  }

  @Test
  void test_getAppByName_dataInsightsApp(TestNamespace ns) {
    String appName = "DataInsightsApplication";

    App app = Apps.getByName(appName);

    assertNotNull(app, "DataInsightsApplication should exist");
    assertEquals(appName, app.getName(), "App name should match");
    assertNotNull(app.getId(), "App should have an ID");
    assertNotNull(app.getFullyQualifiedName(), "App should have an FQN");
  }

  @Test
  void test_getAppByName_withFields(TestNamespace ns) {
    String appName = "SearchIndexingApplication";

    App app = Apps.getByName(appName, "owners,pipelines");

    assertNotNull(app, "SearchIndexingApplication should exist");
    assertEquals(appName, app.getName(), "App name should match");
    assertNotNull(app.getId(), "App should have an ID");
  }

  @Test
  void test_getAppById(TestNamespace ns) {
    String appName = "DataInsightsApplication";

    App appByName = Apps.getByName(appName);
    assertNotNull(appByName, "DataInsightsApplication should exist");

    String appId = appByName.getId().toString();

    App appById = Apps.get(appId);

    assertNotNull(appById, "App retrieved by ID should not be null");
    assertEquals(appByName.getId(), appById.getId(), "App IDs should match");
    assertEquals(appByName.getName(), appById.getName(), "App names should match");
  }

  @Test
  void test_findAppByName(TestNamespace ns) {
    String appName = "SearchIndexingApplication";

    App app = Apps.findByName(appName).fetch();

    assertNotNull(app, "App found by name should not be null");
    assertEquals(appName, app.getName(), "App name should match");
    assertNotNull(app.getId(), "App should have an ID");
  }

  @Test
  void test_findAppById(TestNamespace ns) {
    String appName = "DataInsightsApplication";

    App appByName = Apps.getByName(appName);
    String appId = appByName.getId().toString();

    App app = Apps.find(appId).fetch();

    assertNotNull(app, "App found by ID should not be null");
    assertEquals(appId, app.getId().toString(), "App ID should match");
  }

  @Test
  void test_findAppWithFields(TestNamespace ns) {
    String appName = "SearchIndexingApplication";

    App app = Apps.findByName(appName).withFields("owners", "pipelines").fetch();

    assertNotNull(app, "App found with fields should not be null");
    assertEquals(appName, app.getName(), "App name should match");
  }

  @Test
  @org.junit.jupiter.api.Disabled("Requires AppMarketPlaceDefinition to be created first")
  void test_installCustomApp(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String appName = ns.prefix("customApp");

    CreateApp createRequest = new CreateApp();
    createRequest.setName(appName);
    createRequest.setDescription("Test custom application");

    App installedApp =
        Apps.install().name(appName).withDescription("Test custom application").execute();

    assertNotNull(installedApp, "Installed app should not be null");
    assertEquals(appName, installedApp.getName(), "Installed app name should match");
    assertNotNull(installedApp.getId(), "Installed app should have an ID");

    Apps.uninstall(appName, true);
  }

  @Test
  @org.junit.jupiter.api.Disabled("Requires AppMarketPlaceDefinition to be created first")
  void test_installAppWithDisplayName(TestNamespace ns) {
    String appName = ns.prefix("displayNameApp");

    App installedApp =
        Apps.install()
            .name(appName)
            .withDisplayName("My Custom App")
            .withDescription("App with display name")
            .execute();

    assertNotNull(installedApp, "Installed app should not be null");
    assertEquals(appName, installedApp.getName(), "App name should match");
    assertEquals("My Custom App", installedApp.getDisplayName(), "Display name should match");

    Apps.uninstall(appName, true);
  }

  @Test
  @org.junit.jupiter.api.Disabled("Requires AppMarketPlaceDefinition to be created first")
  void test_uninstallApp(TestNamespace ns) {
    String appName = ns.prefix("uninstallApp");

    App installedApp =
        Apps.install().name(appName).withDescription("App to be uninstalled").execute();

    assertNotNull(installedApp, "App should be installed");

    Apps.uninstall(appName, false);

    assertThrows(
        Exception.class,
        () -> Apps.getByName(appName),
        "App should not be retrievable after soft delete");
  }

  @Test
  @org.junit.jupiter.api.Disabled("Requires AppMarketPlaceDefinition to be created first")
  void test_uninstallAppHardDelete(TestNamespace ns) {
    String appName = ns.prefix("hardDeleteApp");

    App installedApp =
        Apps.install().name(appName).withDescription("App to be hard deleted").execute();

    assertNotNull(installedApp, "App should be installed");

    Apps.uninstall(appName, true);

    assertThrows(
        Exception.class, () -> Apps.getByName(appName), "App should not exist after hard delete");
  }

  @Test
  @org.junit.jupiter.api.Disabled("Requires AppMarketPlaceDefinition to be created first")
  void test_deleteAppById(TestNamespace ns) {
    String appName = ns.prefix("deleteByIdApp");

    App installedApp =
        Apps.install().name(appName).withDescription("App to be deleted by ID").execute();

    assertNotNull(installedApp, "App should be installed");
    String appId = installedApp.getId().toString();

    Apps.delete(appId);

    assertThrows(
        Exception.class, () -> Apps.get(appId), "App should not be retrievable after deletion");
  }

  @Test
  void test_getAppByName_nonExistent(TestNamespace ns) {
    String nonExistentAppName = ns.prefix("nonExistentApp");

    assertThrows(
        Exception.class,
        () -> Apps.getByName(nonExistentAppName),
        "Getting non-existent app should throw exception");
  }

  @Test
  void test_getAppById_nonExistent(TestNamespace ns) {
    String nonExistentId = "00000000-0000-0000-0000-000000000000";

    assertThrows(
        Exception.class,
        () -> Apps.get(nonExistentId),
        "Getting app with non-existent ID should throw exception");
  }

  @Test
  void test_deleteSystemApp_400(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();

    String systemAppName = ns.prefix("systemApp");

    CreateAppMarketPlaceDefinitionReq marketPlaceReq =
        new CreateAppMarketPlaceDefinitionReq()
            .withName(systemAppName)
            .withDisplayName("System App Test")
            .withDescription("A system application for testing")
            .withFeatures("test features")
            .withDeveloper("Test Developer")
            .withDeveloperUrl("https://www.example.com")
            .withPrivacyPolicyUrl("https://www.example.com/privacy")
            .withSupportEmail("support@example.com")
            .withClassName("org.openmetadata.service.resources.apps.TestApp")
            .withAppType(AppType.Internal)
            .withScheduleType(ScheduleType.Scheduled)
            .withRuntime(new ScheduledExecutionContext().withEnabled(true))
            .withAppConfiguration(new HashMap<>())
            .withPermission(NativeAppPermission.All)
            .withSystem(true);

    AppMarketPlaceDefinition marketPlaceDef =
        httpClient.execute(
            HttpMethod.POST,
            "/v1/apps/marketplace",
            marketPlaceReq,
            AppMarketPlaceDefinition.class);

    CreateApp createApp =
        new CreateApp()
            .withName(marketPlaceDef.getName())
            .withAppConfiguration(marketPlaceDef.getAppConfiguration())
            .withAppSchedule(new AppSchedule().withScheduleTimeline(ScheduleTimeline.HOURLY));

    App systemApp = Apps.install().name(createApp.getName()).execute();

    assertNotNull(systemApp);

    Exception exception =
        assertThrows(
            Exception.class,
            () -> Apps.delete(systemApp.getId().toString()),
            "System app should not be deletable");
    assertTrue(
        exception.getMessage().contains("SystemApp")
            || exception.getMessage().contains("can not be deleted"));
  }

  @Test
  void test_triggerApp_200(TestNamespace ns) throws Exception {
    assumeFalse(
        TestSuiteBootstrap.isK8sEnabled(), "App trigger not compatible with K8s pipeline backend");
    String appName = "SearchIndexingApplication";

    waitForAppJobCompletion(appName);
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    Long previousStartTime = readLatestRunStartTime(httpClient, appName);

    // try-with-resources ensures awaitAppIdle always runs and fails loudly on timeout when the
    // test body succeeds, while attaching any cleanup timeout as suppressed instead of masking
    // an assertion failure from the try body.
    try (AutoCloseable ignored = () -> awaitAppIdle(appName)) {
      // Wait for any in-flight job to finish, then trigger
      Awaitility.await("Trigger " + appName)
          .atMost(Duration.ofMinutes(2))
          .pollInterval(Duration.ofSeconds(3))
          .ignoreException(ConflictException.class)
          .until(
              () -> {
                Apps.trigger(appName).run();
                return true;
              });

      Awaitility.await("Wait for app run record to be available")
          .atMost(Duration.ofSeconds(30))
          .pollDelay(Duration.ofMillis(500))
          .pollInterval(Duration.ofSeconds(2))
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                AppRunRecord run =
                    httpClient.execute(
                        HttpMethod.GET,
                        "/v1/apps/name/" + appName + "/runs/latest",
                        null,
                        AppRunRecord.class);
                assertNotNull(run);
                assertNotNull(run.getStatus());
                assertTrue(
                    previousStartTime == null
                        || (run.getStartTime() != null && run.getStartTime() > previousStartTime),
                    "Expected a new run record newer than " + previousStartTime);
                assertEquals(
                    "admin",
                    run.getTriggeredBy(),
                    "On-demand run must record the principal that triggered it");
              });
    }
  }

  @Test
  void test_triggerApp_withCustomConfig(TestNamespace ns) throws Exception {
    String appName = "SearchIndexingApplication";
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();

    waitForAppJobCompletion(appName);

    Map<String, Object> config = new HashMap<>();
    config.put("batchSize", 1234);

    try (AutoCloseable ignored = () -> awaitAppIdle(appName)) {
      Awaitility.await("Trigger app with custom config")
          .atMost(Duration.ofMinutes(2))
          .pollDelay(Duration.ofMillis(500))
          .pollInterval(Duration.ofSeconds(3))
          .ignoreException(ConflictException.class)
          .until(
              () -> {
                httpClient.execute(
                    HttpMethod.POST, "/v1/apps/trigger/" + appName, config, Void.class);
                return true;
              });

      Awaitility.await("Wait for app run with custom config")
          .atMost(Duration.ofSeconds(30))
          .pollDelay(Duration.ofMillis(500))
          .pollInterval(Duration.ofSeconds(2))
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                AppRunRecord run =
                    httpClient.execute(
                        HttpMethod.GET,
                        "/v1/apps/name/" + appName + "/runs/latest",
                        null,
                        AppRunRecord.class);
                assertNotNull(run);
                assertNotNull(run.getConfig());
                assertEquals(1234, run.getConfig().get("batchSize"));
              });
    }
  }

  @Test
  void test_triggerApp_400_invalidConfig(TestNamespace ns) {
    String appName = "SearchIndexingApplication";
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();

    Map<String, Object> config = new HashMap<>();
    config.put("thisShouldFail", "but will it?");

    Exception exception =
        assertThrows(
            Exception.class,
            () ->
                httpClient.execute(
                    HttpMethod.POST, "/v1/apps/trigger/" + appName, config, Void.class));
    assertTrue(exception.getMessage().contains("thisShouldFail"));
  }

  @Test
  void test_triggerApp_triggerOnlyPrincipalCannotOverrideConfiguration(TestNamespace ns) {
    String trigger = "/v1/apps/trigger/SearchIndexingApplication";
    HttpClient dataSteward = dataStewardClient(ns).getHttpClient();

    Map<String, Object> configurationKey = new HashMap<>();
    configurationKey.put("notAConfiguredKey", true);
    OpenMetadataException denied =
        assertThrows(
            OpenMetadataException.class,
            () -> dataSteward.execute(HttpMethod.POST, trigger, configurationKey, Void.class));
    assertEquals(403, denied.getStatusCode());
    assertTrue(denied.getMessage().contains("EditAll"), denied.getMessage());

    Map<String, Object> undeclaredParameter =
        Map.of("entityLink", "<#E::databaseService::my_service>");
    OpenMetadataException rejected =
        assertThrows(
            OpenMetadataException.class,
            () -> dataSteward.execute(HttpMethod.POST, trigger, undeclaredParameter, Void.class));
    assertEquals(403, rejected.getStatusCode(), rejected.getMessage());
    assertTrue(rejected.getMessage().contains("EditAll"), rejected.getMessage());
  }

  /**
   * An app's bot is the account named after the app. When a person already holds that name,
   * installing the app must refuse rather than turn the person's account into the bot, which would
   * hand the app's privileges to whoever signs in as that person.
   */
  @Test
  void test_installApp_doesNotAdoptAPersonsAccountAsItsBot(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    String appName = "BotNameTaken" + suffix;
    String botName = appName + "Bot";
    admin
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/apps/marketplace",
            new CreateAppMarketPlaceDefinitionReq()
                .withName(appName)
                .withDisplayName("Bot Name Taken")
                .withDescription("An app whose bot name a person already holds")
                .withFeatures("test features")
                .withDeveloper("Test Developer")
                .withDeveloperUrl("https://www.example.com")
                .withPrivacyPolicyUrl("https://www.example.com/privacy")
                .withSupportEmail("support@example.com")
                .withClassName("org.openmetadata.service.resources.apps.TestApp")
                .withAppType(AppType.Internal)
                .withScheduleType(ScheduleType.Scheduled)
                .withRuntime(new ScheduledExecutionContext().withEnabled(true))
                .withAppConfiguration(new HashMap<>())
                .withPermission(NativeAppPermission.All),
            AppMarketPlaceDefinition.class);
    CreateUser createPerson =
        new CreateUser().withName(botName).withEmail("bot_name_taken_" + suffix + "@test.om.org");
    User person = ns.trackRoot(Entity.USER, admin.users().create(createPerson));

    OpenMetadataException refused =
        assertThrows(OpenMetadataException.class, () -> Apps.install().name(appName).execute());
    assertEquals(400, refused.getStatusCode(), refused.getMessage());

    User saved = admin.users().get(person.getId().toString());
    assertNotEquals(Boolean.TRUE, saved.getIsBot());
    assertEquals(person.getVersion(), saved.getVersion());
    assertThrows(OpenMetadataException.class, () -> admin.bots().getByName(botName));
    assertThrows(OpenMetadataException.class, () -> Apps.getByName(appName));
  }

  /**
   * A user of its own holding the seeded DataSteward role. The shared data-steward client only mints
   * a token, so its account exists only if another test happened to create it first.
   */
  private static OpenMetadataClient dataStewardClient(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String name = "trigger_steward_" + UUID.randomUUID().toString().substring(0, 8);
    CreateUser createUser = new CreateUser();
    createUser.setName(name);
    createUser.setEmail(name + "@test.om.org");
    createUser.setRoles(List.of(admin.roles().getByName("DataSteward").getId()));
    User steward = ns.trackRoot(Entity.USER, admin.users().create(createUser));
    return SdkClients.createClient(
        steward.getName(), steward.getEmail(), new String[] {"DataSteward"});
  }

  @Test
  @org.junit.jupiter.api.Disabled("Job timing issues - job completion wait not reliable")
  void test_listAppRuns_orderedByNewestFirst(TestNamespace ns) throws Exception {
    String appName = "SearchIndexingApplication";
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();

    waitForAppJobCompletion(appName);
    Apps.trigger(appName).run();
    Thread.sleep(1000);
    waitForAppJobCompletion(appName);
    Thread.sleep(500);
    Apps.trigger(appName).run();
    Thread.sleep(2000);

    String responseJson =
        httpClient.executeForString(
            HttpMethod.GET, "/v1/apps/name/" + appName + "/status", null, null);

    ResultList<AppRunRecord> runList =
        JsonUtils.readValue(responseJson, new TypeReference<ResultList<AppRunRecord>>() {});

    assertNotNull(runList);
    assertTrue(runList.getData().size() >= 2);

    for (int i = 0; i < runList.getData().size() - 1; i++) {
      AppRunRecord current = runList.getData().get(i);
      AppRunRecord next = runList.getData().get(i + 1);
      assertTrue(
          current.getStartTime() >= next.getStartTime(), "App runs should be ordered newest first");
    }
  }

  @Test
  void test_triggerNoTriggerApp_400(TestNamespace ns) {
    String appName = "ExampleAppNoTrigger";

    Exception exception =
        assertThrows(
            Exception.class,
            () -> Apps.trigger(appName).run(),
            "App that doesn't support manual trigger should fail");
    assertTrue(
        exception.getMessage().contains("does not support manual trigger")
            || exception.getMessage().contains("not found"));
  }

  @Test
  void test_listAppsReturnsBotField(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();

    String responseJson =
        httpClient.executeForString(HttpMethod.GET, "/v1/apps?fields=*&limit=1000", null, null);

    ResultList<App> apps =
        JsonUtils.readValue(responseJson, new TypeReference<ResultList<App>>() {});

    assertNotNull(apps);
    assertNotNull(apps.getData());
    assertFalse(apps.getData().isEmpty());

    App searchIndexApp =
        apps.getData().stream()
            .filter(app -> "SearchIndexingApplication".equals(app.getName()))
            .findFirst()
            .orElse(null);

    assertNotNull(searchIndexApp, "SearchIndexingApplication should exist");
    assertNotNull(searchIndexApp.getBot(), "Bot field should be present in list API response");
  }

  @Test
  void test_listApps_filterBySingleAgentType(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();

    String appName1 = ns.prefix("testAppMetadata1");
    String appName2 = ns.prefix("testAppMetadata2");

    try {
      CreateAppMarketPlaceDefinitionReq marketPlaceReq1 =
          new CreateAppMarketPlaceDefinitionReq()
              .withName(appName1)
              .withDisplayName("Metadata App 1")
              .withDescription("Test Metadata app 1")
              .withFeatures("test features")
              .withDeveloper("Test Developer")
              .withDeveloperUrl("https://www.example.com")
              .withPrivacyPolicyUrl("https://www.example.com/privacy")
              .withSupportEmail("support@example.com")
              .withClassName("org.openmetadata.service.resources.apps.TestApp")
              .withAppType(AppType.Internal)
              .withScheduleType(ScheduleType.Scheduled)
              .withRuntime(new ScheduledExecutionContext().withEnabled(true))
              .withAppConfiguration(new HashMap<>())
              .withPermission(NativeAppPermission.All)
              .withAgentType(org.openmetadata.schema.entity.app.AgentType.Metadata);

      CreateAppMarketPlaceDefinitionReq marketPlaceReq2 =
          new CreateAppMarketPlaceDefinitionReq()
              .withName(appName2)
              .withDisplayName("Metadata App 2")
              .withDescription("Test Metadata app")
              .withFeatures("test features")
              .withDeveloper("Test Developer")
              .withDeveloperUrl("https://www.example.com")
              .withPrivacyPolicyUrl("https://www.example.com/privacy")
              .withSupportEmail("support@example.com")
              .withClassName("org.openmetadata.service.resources.apps.TestApp")
              .withAppType(AppType.Internal)
              .withScheduleType(ScheduleType.Scheduled)
              .withRuntime(new ScheduledExecutionContext().withEnabled(true))
              .withAppConfiguration(new HashMap<>())
              .withPermission(NativeAppPermission.All)
              .withAgentType(org.openmetadata.schema.entity.app.AgentType.Metadata);

      AppMarketPlaceDefinition marketPlaceDef1 =
          httpClient.execute(
              HttpMethod.POST,
              "/v1/apps/marketplace",
              marketPlaceReq1,
              AppMarketPlaceDefinition.class);

      AppMarketPlaceDefinition marketPlaceDef2 =
          httpClient.execute(
              HttpMethod.POST,
              "/v1/apps/marketplace",
              marketPlaceReq2,
              AppMarketPlaceDefinition.class);

      App app1 =
          Apps.install()
              .name(marketPlaceDef1.getName())
              .withDescription("Metadata test app 1")
              .execute();

      App app2 =
          Apps.install()
              .name(marketPlaceDef2.getName())
              .withDescription("Metadata test app")
              .execute();

      String responseJson =
          httpClient.executeForString(HttpMethod.GET, "/v1/apps?agentType=Metadata", null, null);
      ResultList<App> apps =
          JsonUtils.readValue(responseJson, new TypeReference<ResultList<App>>() {});

      assertNotNull(apps);
      assertNotNull(apps.getData());

      boolean foundApp1 = apps.getData().stream().anyMatch(app -> app.getName().equals(appName1));
      boolean foundApp2 = apps.getData().stream().anyMatch(app -> app.getName().equals(appName2));
      assertTrue(
          foundApp1 && foundApp2,
          "Both Metadata apps should be found when filtering by Metadata agent type");

      // Exclusion coverage: a non-matching agent type must not return the Metadata apps,
      // so a no-op filter that returns everything fails here.
      String excludedJson =
          httpClient.executeForString(
              HttpMethod.GET, "/v1/apps?agentType=NonMatchingType", null, null);
      ResultList<App> excluded =
          JsonUtils.readValue(excludedJson, new TypeReference<ResultList<App>>() {});
      boolean app1Excluded =
          excluded.getData().stream().noneMatch(app -> app.getName().equals(appName1));
      boolean app2Excluded =
          excluded.getData().stream().noneMatch(app -> app.getName().equals(appName2));
      assertTrue(
          app1Excluded && app2Excluded,
          "Metadata apps must be excluded when filtering by a non-matching agent type");

    } finally {
      try {
        Apps.uninstall(appName1, true);
      } catch (Exception ignored) {
      }
      try {
        Apps.uninstall(appName2, true);
      } catch (Exception ignored) {
      }
    }
  }

  @Test
  void test_listApps_filterByAgentTypeWithWhitespace(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();

    String responseJson =
        httpClient.executeForString(
            HttpMethod.GET, "/v1/apps?agentType= Metadata , NonExistent ", null, null);
    ResultList<App> apps =
        JsonUtils.readValue(responseJson, new TypeReference<ResultList<App>>() {});

    assertNotNull(apps);
    assertNotNull(apps.getData());
  }

  @Test
  void test_listApps_filterByEmptyAgentType(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();

    String responseJson =
        httpClient.executeForString(HttpMethod.GET, "/v1/apps?agentType=", null, null);
    ResultList<App> apps =
        JsonUtils.readValue(responseJson, new TypeReference<ResultList<App>>() {});

    assertNotNull(apps);
    assertNotNull(apps.getData());
  }

  @Test
  void test_listApps_filterByNonExistentAgentType(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();

    String responseJson =
        httpClient.executeForString(
            HttpMethod.GET, "/v1/apps?agentType=NonExistentAgentType", null, null);
    ResultList<App> apps =
        JsonUtils.readValue(responseJson, new TypeReference<ResultList<App>>() {});

    assertNotNull(apps);
    assertNotNull(apps.getData());
  }

  @Test
  void test_listApps_combineAgentTypeWithOtherFilters(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();

    String responseJson =
        httpClient.executeForString(
            HttpMethod.GET, "/v1/apps?agentType=Metadata&limit=50", null, null);
    ResultList<App> apps =
        JsonUtils.readValue(responseJson, new TypeReference<ResultList<App>>() {});

    assertNotNull(apps);
    assertNotNull(apps.getData());
    assertTrue(apps.getData().size() <= 50);
  }

  @Test
  void test_appBotRole_withoutImpersonation(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = "noImpApp" + System.currentTimeMillis();

    try {
      CreateAppMarketPlaceDefinitionReq marketPlaceReq =
          new CreateAppMarketPlaceDefinitionReq()
              .withName(appName)
              .withDisplayName("No Impersonation App")
              .withDescription("Test app without impersonation")
              .withFeatures("test features")
              .withDeveloper("Test Developer")
              .withDeveloperUrl("https://www.example.com")
              .withPrivacyPolicyUrl("https://www.example.com/privacy")
              .withSupportEmail("support@example.com")
              .withClassName("org.openmetadata.service.resources.apps.TestApp")
              .withAppType(AppType.Internal)
              .withScheduleType(ScheduleType.Scheduled)
              .withRuntime(new ScheduledExecutionContext().withEnabled(true))
              .withAppConfiguration(new HashMap<>())
              .withPermission(NativeAppPermission.All);

      AppMarketPlaceDefinition marketPlaceDef =
          httpClient.execute(
              HttpMethod.POST,
              "/v1/apps/marketplace",
              marketPlaceReq,
              AppMarketPlaceDefinition.class);

      CreateApp createApp =
          new CreateApp()
              .withName(marketPlaceDef.getName())
              .withDisplayName(marketPlaceDef.getDisplayName())
              .withAppConfiguration(marketPlaceDef.getAppConfiguration())
              .withAppSchedule(new AppSchedule().withScheduleTimeline(ScheduleTimeline.HOURLY))
              .withAllowBotImpersonation(false);

      App app = httpClient.execute(HttpMethod.POST, "/v1/apps", createApp, App.class);
      assertNotNull(app);

      App retrievedApp =
          httpClient.execute(
              HttpMethod.GET, "/v1/apps/name/" + appName + "?fields=bot", null, App.class);
      assertNotNull(retrievedApp.getBot(), "Bot should be created for the app");
      assertEquals("No Impersonation App", retrievedApp.getBot().getDisplayName());

      String botUserName = appName + "Bot";
      assertEquals(
          "No Impersonation App",
          SdkClients.adminClient().bots().getByName(botUserName).getDisplayName());
      User botUser =
          httpClient.execute(
              HttpMethod.GET,
              "/v1/users/name/" + botUserName + "?fields=roles,allowImpersonation",
              null,
              User.class);

      assertNotNull(botUser.getRoles(), "Bot user should have roles assigned");
      assertEquals("No Impersonation App", botUser.getDisplayName());
      assertTrue(
          botUser.getRoles().stream().anyMatch(r -> r.getName().equals(APP_BOT_ROLE)),
          "Bot without impersonation should have ApplicationBotRole");
      assertTrue(
          botUser.getRoles().stream()
              .noneMatch(r -> r.getName().equals(APP_BOT_IMPERSONATION_ROLE)),
          "Bot without impersonation should NOT have ApplicationBotImpersonationRole");
      assertFalse(
          Boolean.TRUE.equals(botUser.getAllowImpersonation()),
          "Bot without impersonation should have allowImpersonation disabled");

    } finally {
      try {
        Apps.uninstall(appName, true);
      } catch (Exception ignored) {
      }
    }
  }

  @Test
  void test_appBotRole_withImpersonation(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = "impApp" + System.currentTimeMillis();

    try {
      CreateAppMarketPlaceDefinitionReq marketPlaceReq =
          new CreateAppMarketPlaceDefinitionReq()
              .withName(appName)
              .withDisplayName("With Impersonation App")
              .withDescription("Test app with impersonation")
              .withFeatures("test features")
              .withDeveloper("Test Developer")
              .withDeveloperUrl("https://www.example.com")
              .withPrivacyPolicyUrl("https://www.example.com/privacy")
              .withSupportEmail("support@example.com")
              .withClassName("org.openmetadata.service.resources.apps.TestApp")
              .withAppType(AppType.Internal)
              .withScheduleType(ScheduleType.Scheduled)
              .withRuntime(new ScheduledExecutionContext().withEnabled(true))
              .withAppConfiguration(new HashMap<>())
              .withPermission(NativeAppPermission.All);

      AppMarketPlaceDefinition marketPlaceDef =
          httpClient.execute(
              HttpMethod.POST,
              "/v1/apps/marketplace",
              marketPlaceReq,
              AppMarketPlaceDefinition.class);

      CreateApp createApp =
          new CreateApp()
              .withName(marketPlaceDef.getName())
              .withDisplayName(marketPlaceDef.getDisplayName())
              .withAppConfiguration(marketPlaceDef.getAppConfiguration())
              .withAppSchedule(new AppSchedule().withScheduleTimeline(ScheduleTimeline.HOURLY))
              .withAllowBotImpersonation(true);

      App app = httpClient.execute(HttpMethod.POST, "/v1/apps", createApp, App.class);
      assertNotNull(app);

      App retrievedApp =
          httpClient.execute(
              HttpMethod.GET, "/v1/apps/name/" + appName + "?fields=bot", null, App.class);
      assertNotNull(retrievedApp.getBot(), "Bot should be created for the app");
      assertEquals("With Impersonation App", retrievedApp.getBot().getDisplayName());

      String botUserName = appName + "Bot";
      assertEquals(
          "With Impersonation App",
          SdkClients.adminClient().bots().getByName(botUserName).getDisplayName());
      User botUser =
          httpClient.execute(
              HttpMethod.GET,
              "/v1/users/name/" + botUserName + "?fields=roles,allowImpersonation",
              null,
              User.class);

      assertNotNull(botUser.getRoles(), "Bot user should have roles assigned");
      assertEquals("With Impersonation App", botUser.getDisplayName());
      assertTrue(
          botUser.getRoles().stream().anyMatch(r -> r.getName().equals(APP_BOT_IMPERSONATION_ROLE)),
          "Bot with impersonation should have ApplicationBotImpersonationRole");
      assertTrue(
          Boolean.TRUE.equals(botUser.getAllowImpersonation()),
          "Bot with impersonation should have allowImpersonation enabled");

    } finally {
      try {
        Apps.uninstall(appName, true);
      } catch (Exception ignored) {
      }
    }
  }

  @Test
  void test_appBotImpersonation_requiresAdmin(TestNamespace ns) throws Exception {
    HttpClient adminHttpClient = SdkClients.adminClient().getHttpClient();
    HttpClient nonAdminHttpClient = SdkClients.user1Client().getHttpClient();
    String appName = "nonAdminImpApp" + System.currentTimeMillis();

    try {
      CreateAppMarketPlaceDefinitionReq marketPlaceReq =
          new CreateAppMarketPlaceDefinitionReq()
              .withName(appName)
              .withDisplayName("Non-Admin Impersonation App")
              .withDescription("Test app that requires admin for impersonation")
              .withFeatures("test features")
              .withDeveloper("Test Developer")
              .withDeveloperUrl("https://www.example.com")
              .withPrivacyPolicyUrl("https://www.example.com/privacy")
              .withSupportEmail("support@example.com")
              .withClassName("org.openmetadata.service.resources.apps.TestApp")
              .withAppType(AppType.Internal)
              .withScheduleType(ScheduleType.Scheduled)
              .withRuntime(new ScheduledExecutionContext().withEnabled(true))
              .withAppConfiguration(new HashMap<>())
              .withPermission(NativeAppPermission.All);

      adminHttpClient.execute(
          HttpMethod.POST, "/v1/apps/marketplace", marketPlaceReq, AppMarketPlaceDefinition.class);

      CreateApp createApp =
          new CreateApp()
              .withName(appName)
              .withAppConfiguration(new HashMap<>())
              .withAppSchedule(new AppSchedule().withScheduleTimeline(ScheduleTimeline.HOURLY))
              .withAllowBotImpersonation(true);

      Exception exception =
          assertThrows(
              Exception.class,
              () -> nonAdminHttpClient.execute(HttpMethod.POST, "/v1/apps", createApp, App.class),
              "Non-admin should not be able to create app with bot impersonation enabled");
      assertTrue(
          exception.getMessage().contains("admin")
              || exception.getMessage().contains("Authorization"),
          "Error should mention admin or authorization: " + exception.getMessage());

    } finally {
      try {
        Apps.uninstall(appName, true);
      } catch (Exception ignored) {
      }
    }
  }

  @Test
  void test_autopilotSuspendResume(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String autopilotAppName = "AutoPilotApplication";

    // Get AutoPilot app
    App autopilotApp = Apps.getByName(autopilotAppName);
    assertNotNull(autopilotApp, "AutoPilot app should exist");
    String appId = autopilotApp.getId().toString();

    // Test 1: Set active to false (suspend workflow)
    String patchRequest1 =
        "[{\"op\":\"replace\",\"path\":\"/appConfiguration/active\",\"value\":false}]";

    // This should work without throwing FlowableException
    httpClient.executeForString(
        HttpMethod.PATCH,
        "/v1/apps/" + appId,
        patchRequest1,
        RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

    // Verify app is updated
    App updatedApp1 = Apps.getByName(autopilotAppName);
    Map<String, Object> appConfig1 = JsonUtils.getMap(updatedApp1.getAppConfiguration());
    assertFalse((Boolean) appConfig1.get("active"), "AutoPilot should be inactive");

    // Test 2: Set active to true (resume workflow)
    String patchRequest2 =
        "[{\"op\":\"replace\",\"path\":\"/appConfiguration/active\",\"value\":true}]";

    // This should also work without throwing exception
    httpClient.executeForString(
        HttpMethod.PATCH,
        "/v1/apps/" + appId,
        patchRequest2,
        RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

    // Verify app is updated
    App updatedApp2 = Apps.getByName(autopilotAppName);
    Map<String, Object> appConfig2 = JsonUtils.getMap(updatedApp2.getAppConfiguration());
    assertTrue((Boolean) appConfig2.get("active"), "AutoPilot should be active");

    // Test 3: Try to suspend again (should be idempotent, no error)
    httpClient.executeForString(
        HttpMethod.PATCH,
        "/v1/apps/" + appId,
        patchRequest1,
        RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

    // Test 4: Try to suspend when already suspended (should not throw error)
    httpClient.executeForString(
        HttpMethod.PATCH,
        "/v1/apps/" + appId,
        patchRequest1,
        RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

    // Resume/activate the AutoPilot application at the end of the test
    httpClient.executeForString(
        HttpMethod.PATCH,
        "/v1/apps/" + appId,
        patchRequest2,
        RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

    // Verify app is active
    App finalApp = Apps.getByName(autopilotAppName);
    Map<String, Object> finalConfig = JsonUtils.getMap(finalApp.getAppConfiguration());
    assertTrue((Boolean) finalConfig.get("active"), "AutoPilot should be active at test end");
  }

  @Test
  void test_autopilotInvalidPayloadDoesNotStartWorkflow(TestNamespace ns) {
    User caller = createAutoPilotTriggerCaller(ns);
    OpenMetadataClient client =
        SdkClients.createClient(caller.getEmail(), caller.getEmail(), new String[] {});
    App app = Apps.getByName("AutoPilotApplication");
    Object originalConfig = app.getAppConfiguration();
    List<String> instancesBefore =
        autoPilotInstances(null).stream().map(ProcessInstance::getId).sorted().toList();
    try {
      setAutoPilotConfig(app, Map.of("active", true));
      String triggerPath = "/v1/apps/trigger/AutoPilotApplication";
      assertEquals(
          400,
          assertThrows(
                  InvalidRequestException.class,
                  () -> client.getHttpClient().executeForString(HttpMethod.POST, triggerPath, null))
              .getStatusCode());
      for (String payload :
          List.of(
              "{}",
              "{\"active\":null}",
              "{\"active\":\"invalid\"}",
              "{\"entityLink\":null}",
              "{\"entityLink\":\"\"}",
              "{\"entityLink\":\" \"}",
              "{\"entityLink\":\"invalid-link\"}")) {
        OpenMetadataClient actor = payload.contains("active") ? SdkClients.adminClient() : client;
        assertEquals(
            400,
            assertThrows(
                    InvalidRequestException.class,
                    () ->
                        actor
                            .getHttpClient()
                            .executeForString(HttpMethod.POST, triggerPath, payload),
                    payload)
                .getStatusCode(),
            payload);
      }
      assertEquals(
          instancesBefore,
          autoPilotInstances(null).stream().map(ProcessInstance::getId).sorted().toList());
    } finally {
      setAutoPilotConfig(app, originalConfig);
    }
  }

  @Test
  void test_autopilotInactiveDoesNotRequireTarget(TestNamespace ns) {
    User caller = createAutoPilotTriggerCaller(ns);
    OpenMetadataClient client =
        SdkClients.createClient(caller.getEmail(), caller.getEmail(), new String[] {});
    App app = Apps.getByName("AutoPilotApplication");
    Object originalConfig = app.getAppConfiguration();
    List<String> instancesBefore =
        autoPilotInstances(null).stream().map(ProcessInstance::getId).sorted().toList();
    try {
      setAutoPilotConfig(app, Map.of("active", false));
      client
          .getHttpClient()
          .executeForString(HttpMethod.POST, "/v1/apps/trigger/AutoPilotApplication", null);
      client
          .getHttpClient()
          .executeForString(HttpMethod.POST, "/v1/apps/trigger/AutoPilotApplication", Map.of());
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.POST,
              "/v1/apps/trigger/AutoPilotApplication",
              Map.of("entityLink", "invalid-link"));
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.POST, "/v1/apps/trigger/AutoPilotApplication", "{\"entityLink\":null}");

      setAutoPilotConfig(app, Map.of("active", true));
      assertThrows(
          ForbiddenException.class,
          () ->
              client
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.POST,
                      "/v1/apps/trigger/AutoPilotApplication",
                      Map.of("active", false)));
      SdkClients.adminClient()
          .getHttpClient()
          .executeForString(
              HttpMethod.POST, "/v1/apps/trigger/AutoPilotApplication", Map.of("active", false));
      SdkClients.adminClient()
          .getHttpClient()
          .executeForString(
              HttpMethod.POST,
              "/v1/apps/trigger/AutoPilotApplication",
              "{\"active\":false,\"entityLink\":null}");
      assertEquals(
          instancesBefore,
          autoPilotInstances(null).stream().map(ProcessInstance::getId).sorted().toList());
    } finally {
      setAutoPilotConfig(app, originalConfig);
    }
  }

  @ParameterizedTest(name = "existingAgent={0}, derivedApp={1}, ownsService={2}")
  @CsvSource({
    "false,false,false", "true,false,false", "false,true,false", "true,true,false",
    "false,false,true", "true,false,true", "false,true,true", "true,true,true"
  })
  void test_autopilotTriggerRequiresTriggerOnEffectiveService(
      boolean existingAgent, boolean derivedApp, boolean ownsService, TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    DatabaseService allowedService = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseService otherService = DatabaseServiceTestFactory.createPostgres(ns);
    User caller =
        ownsService
            ? createAutoPilotTriggerCaller(ns)
            : createAutoPilotTriggerCaller(
                ns, allowedService.getName(), MetadataOperation.TRIGGER, true);
    if (ownsService) {
      allowedService.setOwners(List.of(caller.getEntityReference()));
      admin.databaseServices().update(allowedService.getId().toString(), allowedService);
    }
    OpenMetadataClient client =
        SdkClients.createClient(caller.getEmail(), caller.getEmail(), new String[] {});

    App app = derivedApp ? installDerivedAutoPilot(ns) : Apps.getByName("AutoPilotApplication");
    Object originalConfig = app.getAppConfiguration();
    String triggerPath = "/v1/apps/trigger/" + app.getName();
    String allowedLink = "<#E::databaseService::" + allowedService.getFullyQualifiedName() + ">";
    String otherLink = "<#E::databaseService::" + otherService.getFullyQualifiedName() + ">";
    AsyncExecutor executor =
        ProcessEngines.getDefaultProcessEngine().getProcessEngineConfiguration().getAsyncExecutor();
    boolean executorWasActive = executor.isActive();
    executor.shutdown();
    try {
      IngestionPipeline existing = null;
      if (existingAgent) {
        existing =
            admin
                .ingestionPipelines()
                .create(
                    new CreateIngestionPipeline()
                        .withName(ns.shortPrefix("metadataAgent"))
                        .withDisplayName("Metadata Agent")
                        .withPipelineType(PipelineType.METADATA)
                        .withService(otherService.getEntityReference())
                        .withAirflowConfig(new AirflowConfig().withStartDate(new Date(0)))
                        .withSourceConfig(
                            new SourceConfig().withConfig(new DatabaseServiceMetadataPipeline())));
      }
      setAutoPilotConfig(app, Map.of("active", true, "entityLink", allowedLink));
      assertThrows(
          ForbiddenException.class,
          () ->
              client
                  .getHttpClient()
                  .executeForString(HttpMethod.POST, triggerPath, Map.of("entityLink", otherLink)));
      assertTrue(autoPilotInstances(otherLink).isEmpty());
      assertEquals(
          existingAgent ? 1 : 0,
          admin
              .databaseServices()
              .get(otherService.getId().toString(), "pipelines")
              .getPipelines()
              .size());
      if (existingAgent) {
        IngestionPipeline unchanged = admin.ingestionPipelines().get(existing.getId().toString());
        assertEquals(existing.getDeployed(), unchanged.getDeployed());
        assertEquals(existing.getVersion(), unchanged.getVersion());
        JsonNode runs =
            admin
                .getHttpClient()
                .execute(
                    HttpMethod.GET,
                    "/v1/services/ingestionPipelines/"
                        + existing.getFullyQualifiedName()
                        + "/pipelineStatus",
                    null,
                    JsonNode.class);
        assertTrue(runs.get("data").isEmpty());
      }

      setAutoPilotConfig(app, Map.of("active", true, "entityLink", otherLink));
      assertThrows(
          ForbiddenException.class,
          () -> client.getHttpClient().executeForString(HttpMethod.POST, triggerPath, null));
      assertThrows(
          ForbiddenException.class,
          () -> client.getHttpClient().executeForString(HttpMethod.POST, triggerPath, Map.of()));

      if (!ownsService) {
        assertThrows(
            ForbiddenException.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PATCH,
                        "/v1/services/databaseServices/" + allowedService.getId(),
                        "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"Updated description\"}]",
                        RequestOptions.builder()
                            .header("Content-Type", "application/json-patch+json")
                            .build()));
      }
      client
          .getHttpClient()
          .executeForString(HttpMethod.POST, triggerPath, Map.of("entityLink", allowedLink));
      assertEquals(
          1,
          autoPilotInstances(allowedLink).size(),
          "Authorized active run must start its workflow");
      assertTrue(autoPilotInstances(otherLink).isEmpty());
    } finally {
      try {
        for (String link : List.of(allowedLink, otherLink)) {
          for (ProcessInstance process : autoPilotInstances(link)) {
            WorkflowHandler.getInstance()
                .getRuntimeService()
                .deleteProcessInstance(process.getId(), "test cleanup");
          }
        }
        if (derivedApp) {
          Apps.uninstall(app.getName(), true);
        } else {
          setAutoPilotConfig(app, originalConfig);
        }
      } finally {
        if (executorWasActive) {
          executor.start();
        }
      }
    }
  }

  @ParameterizedTest
  @CsvSource({"EDIT_ALL,true", "TRIGGER,false"})
  void test_autopilotRequiresBothTriggerPermissions(
      MetadataOperation serviceOperation, boolean appTrigger, TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    User caller = createAutoPilotTriggerCaller(ns, service.getName(), serviceOperation, appTrigger);
    OpenMetadataClient client =
        SdkClients.createClient(caller.getEmail(), caller.getEmail(), new String[] {});
    ResourcePermission permission =
        client
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/permissions/databaseService/" + service.getId(),
                null,
                ResourcePermission.class);
    assertTrue(
        permission.getPermissions().stream()
            .anyMatch(
                p ->
                    p.getOperation() == serviceOperation
                        && p.getAccess() == Permission.Access.ALLOW));
    App app = Apps.getByName("AutoPilotApplication");
    Object originalConfig = app.getAppConfiguration();
    String link = "<#E::databaseService::" + service.getFullyQualifiedName() + ">";
    try {
      setAutoPilotConfig(app, Map.of("active", true, "entityLink", link));
      assertThrows(
          ForbiddenException.class,
          () ->
              client
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.POST, "/v1/apps/trigger/AutoPilotApplication", null));
      assertTrue(autoPilotInstances(link).isEmpty());
    } finally {
      setAutoPilotConfig(app, originalConfig);
    }
  }

  private App installDerivedAutoPilot(TestNamespace ns) {
    String name = ns.shortPrefix("derivedApp");
    CreateAppMarketPlaceDefinitionReq request =
        new CreateAppMarketPlaceDefinitionReq()
            .withName(name)
            .withDisplayName("Derived AutoPilot")
            .withDescription("Local application fixture")
            .withFeatures("Service agents")
            .withDeveloper("Test Developer")
            .withDeveloperUrl("https://example.com")
            .withPrivacyPolicyUrl("https://example.com/privacy")
            .withSupportEmail("support@example.com")
            .withClassName(DerivedAutoPilotApp.class.getName())
            .withAppType(AppType.Internal)
            .withScheduleType(ScheduleType.NoSchedule)
            .withRuntime(new ScheduledExecutionContext().withEnabled(true))
            .withAppConfiguration(Map.of("active", true))
            .withPermission(NativeAppPermission.All);
    ns.trackRoot(
        Entity.APP_MARKET_PLACE_DEF,
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.PUT, "/v1/apps/marketplace", request, AppMarketPlaceDefinition.class));
    return Apps.install().name(name).execute();
  }

  /** Shares the suite's installed AutoPilot workflow. */
  public static class DerivedAutoPilotApp extends AutoPilotApp {
    public DerivedAutoPilotApp(CollectionDAO collectionDAO, SearchRepository searchRepository) {
      super(collectionDAO, searchRepository);
    }

    @Override
    public void install(String installedBy) {}

    @Override
    public void uninstall() {
      ApplicationContext.getInstance().unregisterApp(this);
    }
  }

  private List<ProcessInstance> autoPilotInstances(String entityLink) {
    ProcessInstanceQuery query =
        WorkflowHandler.getInstance()
            .getRuntimeService()
            .createProcessInstanceQuery()
            .processDefinitionKey(getTriggerWorkflowId("AutoPilotWorkflow"));
    if (entityLink != null) {
      query.variableValueEquals(
          getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE), entityLink);
    }
    return query.list();
  }

  private User createAutoPilotTriggerCaller(TestNamespace ns) {
    return createAutoPilotTriggerCaller(ns, null, MetadataOperation.TRIGGER, true);
  }

  private User createAutoPilotTriggerCaller(
      TestNamespace ns,
      String serviceName,
      MetadataOperation serviceOperation,
      boolean appTrigger) {
    OpenMetadataClient admin = SdkClients.adminClient();
    List<Rule> rules = new ArrayList<>();
    if (appTrigger) {
      rules.add(
          new Rule()
              .withName("triggerApps")
              .withEffect(Rule.Effect.ALLOW)
              .withResources(List.of(Entity.APPLICATION))
              .withOperations(List.of(MetadataOperation.TRIGGER)));
    }
    if (serviceName != null) {
      rules.add(
          new Rule()
              .withName("serviceOperation")
              .withEffect(Rule.Effect.ALLOW)
              .withResources(List.of(Entity.DATABASE_SERVICE))
              .withOperations(List.of(serviceOperation))
              .withCondition("matchAnyServiceName('" + serviceName + "')"));
      if (serviceOperation == MetadataOperation.TRIGGER) {
        rules.add(
            new Rule()
                .withName("readOnlyService")
                .withEffect(Rule.Effect.DENY)
                .withResources(List.of(Entity.DATABASE_SERVICE))
                .withOperations(List.of(MetadataOperation.EDIT_ALL))
                .withCondition("matchAnyServiceName('" + serviceName + "')"));
      }
    }
    Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy().withName(ns.shortPrefix("triggerPolicy")).withRules(rules)));
    Role role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.shortPrefix("triggerRole"))
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    return ns.trackRoot(
        Entity.USER,
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(ns.shortPrefix("caller"))
                    .withEmail(ns.shortPrefix("caller") + "@example.com")
                    .withRoles(List.of(role.getId()))));
  }

  private void setAutoPilotConfig(App app, Object config) {
    String patch =
        JsonUtils.pojoToJson(
            List.of(Map.of("op", "replace", "path", "/appConfiguration", "value", config)));
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/apps/" + app.getId(),
            patch,
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());
  }

  /** Verify that an enabled app can be installed and a disabled app cannot. */
  @Test
  void test_installEnabledAndDisabledApps(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String enabledAppName = ns.prefix("EnabledApp");
    String disabledAppName = "DisabledTestApp";

    try {
      CreateAppMarketPlaceDefinitionReq enabledMarketPlace =
          new CreateAppMarketPlaceDefinitionReq()
              .withName(enabledAppName)
              .withDisplayName("Enabled Test App")
              .withDescription("An app with default enabled config")
              .withFeatures("test features")
              .withDeveloper("Test Developer")
              .withDeveloperUrl("https://www.example.com")
              .withPrivacyPolicyUrl("https://www.example.com/privacy")
              .withSupportEmail("support@example.com")
              .withClassName("org.openmetadata.service.resources.apps.TestApp")
              .withAppType(AppType.Internal)
              .withScheduleType(ScheduleType.Scheduled)
              .withRuntime(new ScheduledExecutionContext().withEnabled(true))
              .withAppConfiguration(new HashMap<>())
              .withPermission(NativeAppPermission.All);

      httpClient.execute(
          HttpMethod.PUT,
          "/v1/apps/marketplace",
          enabledMarketPlace,
          AppMarketPlaceDefinition.class);

      App installedApp = Apps.install().name(enabledAppName).execute();
      assertNotNull(installedApp);
      assertEquals(enabledAppName, installedApp.getName());

      CreateAppMarketPlaceDefinitionReq disabledMarketPlace =
          new CreateAppMarketPlaceDefinitionReq()
              .withName(disabledAppName)
              .withDisplayName("Disabled Test App")
              .withDescription("An app with enabled=false in its config")
              .withFeatures("test features")
              .withDeveloper("Test Developer")
              .withDeveloperUrl("https://www.example.com")
              .withPrivacyPolicyUrl("https://www.example.com/privacy")
              .withSupportEmail("support@example.com")
              .withClassName("org.openmetadata.service.resources.apps.TestApp")
              .withAppType(AppType.Internal)
              .withScheduleType(ScheduleType.Scheduled)
              .withRuntime(new ScheduledExecutionContext().withEnabled(true))
              .withAppConfiguration(new HashMap<>())
              .withPermission(NativeAppPermission.All);

      httpClient.execute(
          HttpMethod.PUT,
          "/v1/apps/marketplace",
          disabledMarketPlace,
          AppMarketPlaceDefinition.class);

      Exception installException =
          assertThrows(
              Exception.class,
              () -> Apps.install().name(disabledAppName).execute(),
              "Disabled app should not be installable");
      assertTrue(
          installException.getMessage().contains("NotEnabled"),
          "Install error should mention NotEnabled: " + installException.getMessage());
    } finally {
      try {
        Apps.uninstall(enabledAppName, true);
      } catch (Exception ignored) {
      }
      try {
        Apps.uninstall(disabledAppName, true);
      } catch (Exception ignored) {
      }
    }
  }

  /**
   * Verifies that clearing an external app's cron schedule propagates the null
   * scheduleInterval to the bound IngestionPipeline.
   *
   * <p>Bug: updateAppConfig did not call deriveInterval, so the pipeline kept the
   * stale schedule even after the app schedule was cleared.
   *
   * <p>Fix: AbstractNativeApplication.updateAppConfig now syncs scheduleInterval
   * via deriveInterval(app.getAppSchedule()) before persisting the pipeline.
   */
  @Test
  void test_externalAppScheduleSync_clearingCronNullsOutPipelineInterval(TestNamespace ns)
      throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = ns.prefix("extSchedSync");
    String initialCron = "17 4 * * *";

    try {
      AppMarketPlaceDefinition marketPlaceDef = createExternalAppMarketplace(httpClient, appName);

      CreateApp createApp =
          new CreateApp()
              .withName(marketPlaceDef.getName())
              .withAppConfiguration(marketPlaceDef.getAppConfiguration())
              .withAppSchedule(
                  new AppSchedule()
                      .withScheduleTimeline(ScheduleTimeline.CUSTOM)
                      .withCronExpression(initialCron));

      httpClient.execute(HttpMethod.POST, "/v1/apps", createApp, App.class);

      String pipelineFqn = "OpenMetadata." + appName;
      IngestionPipeline pipeline =
          SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn);
      assertEquals(
          initialCron,
          pipeline.getAirflowConfig().getScheduleInterval(),
          "Bound pipeline should have the initial cron schedule");

      App installedApp = Apps.getByName(appName);
      String appId = installedApp.getId().toString();
      String clearCronPatch =
          "[{\"op\":\"replace\",\"path\":\"/appSchedule/scheduleTimeline\",\"value\":\"None\"},"
              + "{\"op\":\"remove\",\"path\":\"/appSchedule/cronExpression\"}]";

      httpClient.executeForString(
          HttpMethod.PATCH,
          "/v1/apps/" + appId,
          clearCronPatch,
          RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

      IngestionPipeline pipelineAfterClear =
          SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn);
      assertNull(
          pipelineAfterClear.getAirflowConfig().getScheduleInterval(),
          "scheduleInterval must be null after app schedule is cleared");

    } finally {
      try {
        Apps.uninstall(appName, true);
      } catch (Exception ignored) {
      }
    }
  }

  /**
   * Verifies that changing an external app's cron expression updates the bound
   * IngestionPipeline's scheduleInterval to the new value.
   *
   * <p>A schedule change must also flip the pipeline's requiresRedeployment flag,
   * which is detected by IngestionPipelineRepository.hasScheduleChanged comparing
   * the old and new scheduleInterval values.
   */
  @Test
  void test_externalAppScheduleSync_changingCronUpdatedPipelineInterval(TestNamespace ns)
      throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = ns.prefix("extSchedChange");
    String initialCron = "17 4 * * *";
    String updatedCron = "30 2 * * *";

    try {
      AppMarketPlaceDefinition marketPlaceDef = createExternalAppMarketplace(httpClient, appName);

      CreateApp createApp =
          new CreateApp()
              .withName(marketPlaceDef.getName())
              .withAppConfiguration(marketPlaceDef.getAppConfiguration())
              .withAppSchedule(
                  new AppSchedule()
                      .withScheduleTimeline(ScheduleTimeline.CUSTOM)
                      .withCronExpression(initialCron));

      httpClient.execute(HttpMethod.POST, "/v1/apps", createApp, App.class);

      App installedApp = Apps.getByName(appName);
      String appId = installedApp.getId().toString();
      String changeCronPatch =
          "[{\"op\":\"replace\",\"path\":\"/appSchedule/cronExpression\",\"value\":\""
              + updatedCron
              + "\"}]";

      httpClient.executeForString(
          HttpMethod.PATCH,
          "/v1/apps/" + appId,
          changeCronPatch,
          RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

      String pipelineFqn = "OpenMetadata." + appName;
      IngestionPipeline pipelineAfterChange =
          SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn);
      assertEquals(
          updatedCron,
          pipelineAfterChange.getAirflowConfig().getScheduleInterval(),
          "scheduleInterval must reflect the updated cron after patching the app schedule");

    } finally {
      try {
        Apps.uninstall(appName, true);
      } catch (Exception ignored) {
      }
    }
  }

  @Test
  void test_externalAppScheduleSync_removingAppScheduleNullsOutPipelineInterval(TestNamespace ns)
      throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = ns.prefix("extSchedRemove");
    String initialCron = "17 4 * * *";

    try {
      AppMarketPlaceDefinition marketPlaceDef = createExternalAppMarketplace(httpClient, appName);

      CreateApp createApp =
          new CreateApp()
              .withName(marketPlaceDef.getName())
              .withAppConfiguration(marketPlaceDef.getAppConfiguration())
              .withAppSchedule(
                  new AppSchedule()
                      .withScheduleTimeline(ScheduleTimeline.CUSTOM)
                      .withCronExpression(initialCron));

      httpClient.execute(HttpMethod.POST, "/v1/apps", createApp, App.class);

      String pipelineFqn = "OpenMetadata." + appName;
      IngestionPipeline pipeline =
          SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn);
      assertEquals(
          initialCron,
          pipeline.getAirflowConfig().getScheduleInterval(),
          "Bound pipeline should have the initial cron schedule");

      App installedApp = Apps.getByName(appName);
      String appId = installedApp.getId().toString();
      String removeSchedulePatch = "[{\"op\":\"remove\",\"path\":\"/appSchedule\"}]";

      httpClient.executeForString(
          HttpMethod.PATCH,
          "/v1/apps/" + appId,
          removeSchedulePatch,
          RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

      IngestionPipeline pipelineAfterRemove =
          SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn);
      assertNull(
          pipelineAfterRemove.getAirflowConfig().getScheduleInterval(),
          "Pipeline scheduleInterval should be null after removing appSchedule");

    } finally {
      try {
        Apps.uninstall(appName, true);
      } catch (Exception ignored) {
      }
    }
  }

  @Test
  void test_externalAppScheduleSync_noneTimelineNullsOutPipelineInterval(TestNamespace ns)
      throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = ns.prefix("extSchedNone");
    String initialCron = "17 4 * * *";

    try {
      AppMarketPlaceDefinition marketPlaceDef = createExternalAppMarketplace(httpClient, appName);

      CreateApp createApp =
          new CreateApp()
              .withName(marketPlaceDef.getName())
              .withAppConfiguration(marketPlaceDef.getAppConfiguration())
              .withAppSchedule(
                  new AppSchedule()
                      .withScheduleTimeline(ScheduleTimeline.CUSTOM)
                      .withCronExpression(initialCron));

      httpClient.execute(HttpMethod.POST, "/v1/apps", createApp, App.class);

      App installedApp = Apps.getByName(appName);
      String appId = installedApp.getId().toString();
      String setNoneTimelinePatch =
          "[{\"op\":\"replace\",\"path\":\"/appSchedule/scheduleTimeline\",\"value\":\"None\"}]";

      httpClient.executeForString(
          HttpMethod.PATCH,
          "/v1/apps/" + appId,
          setNoneTimelinePatch,
          RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

      String pipelineFqn = "OpenMetadata." + appName;
      IngestionPipeline pipelineAfterNone =
          SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn);
      assertNull(
          pipelineAfterNone.getAirflowConfig().getScheduleInterval(),
          "Pipeline scheduleInterval should be null when scheduleTimeline is None, even if cronExpression remains");

    } finally {
      try {
        Apps.uninstall(appName, true);
      } catch (Exception ignored) {
      }
    }
  }

  @Test
  void test_externalAppScheduleSync_nullScheduleNullsOutPipelineInterval(TestNamespace ns)
      throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = ns.prefix("extSchedNullTL");
    String initialCron = "17 4 * * *";

    try {
      AppMarketPlaceDefinition marketPlaceDef = createExternalAppMarketplace(httpClient, appName);

      CreateApp createApp =
          new CreateApp()
              .withName(marketPlaceDef.getName())
              .withAppConfiguration(marketPlaceDef.getAppConfiguration())
              .withAppSchedule(
                  new AppSchedule()
                      .withScheduleTimeline(ScheduleTimeline.CUSTOM)
                      .withCronExpression(initialCron));

      httpClient.execute(HttpMethod.POST, "/v1/apps", createApp, App.class);

      App installedApp = Apps.getByName(appName);
      String appId = installedApp.getId().toString();
      String removeSchedulePatch = "[{\"op\":\"remove\",\"path\":\"/appSchedule\"}]";

      httpClient.executeForString(
          HttpMethod.PATCH,
          "/v1/apps/" + appId,
          removeSchedulePatch,
          RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

      String pipelineFqn = "OpenMetadata." + appName;
      IngestionPipeline pipelineAfterNullSchedule =
          SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn);
      assertNull(
          pipelineAfterNullSchedule.getAirflowConfig().getScheduleInterval(),
          "Pipeline scheduleInterval should be null when appSchedule is removed");

    } finally {
      try {
        Apps.uninstall(appName, true);
      } catch (Exception ignored) {
      }
    }
  }

  @Test
  void test_externalAppScheduleTimezone_syncsToPipelineAndRejectsUnknownZone(TestNamespace ns)
      throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = ns.prefix("extSchedTz");
    RequestOptions patchOptions =
        RequestOptions.builder().header("Content-Type", "application/json-patch+json").build();

    try {
      AppMarketPlaceDefinition marketPlaceDef = createExternalAppMarketplace(httpClient, appName);

      CreateApp createApp =
          new CreateApp()
              .withName(marketPlaceDef.getName())
              .withAppConfiguration(marketPlaceDef.getAppConfiguration())
              .withAppSchedule(
                  new AppSchedule()
                      .withScheduleTimeline(ScheduleTimeline.CUSTOM)
                      .withCronExpression("17 4 * * *")
                      .withTimezone(" Europe/Tallinn "));

      App installedApp = httpClient.execute(HttpMethod.POST, "/v1/apps", createApp, App.class);
      assertEquals(
          "Europe/Tallinn",
          installedApp.getAppSchedule().getTimezone(),
          "The zone id must be stored trimmed; Kubernetes rejects a padded spec.timeZone");

      String pipelineFqn = "OpenMetadata." + appName;
      IngestionPipeline pipeline =
          SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn);
      assertEquals(
          "Europe/Tallinn",
          pipeline.getAirflowConfig().getPipelineTimezone(),
          "Bound pipeline must run in the app schedule timezone");

      String appId = installedApp.getId().toString();
      String changeZonePatch =
          "[{\"op\":\"replace\",\"path\":\"/appSchedule/timezone\",\"value\":\"America/New_York\"}]";
      httpClient.executeForString(
          HttpMethod.PATCH, "/v1/apps/" + appId, changeZonePatch, patchOptions);

      IngestionPipeline pipelineAfterChange =
          SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn);
      assertEquals(
          "America/New_York", pipelineAfterChange.getAirflowConfig().getPipelineTimezone());

      String badZonePatch =
          "[{\"op\":\"replace\",\"path\":\"/appSchedule/timezone\",\"value\":\"Mars/Olympus\"}]";
      assertThrows(
          Exception.class,
          () ->
              httpClient.executeForString(
                  HttpMethod.PATCH, "/v1/apps/" + appId, badZonePatch, patchOptions),
          "An unknown zone id must be rejected");
      assertEquals(
          "America/New_York",
          Apps.getByName(appName).getAppSchedule().getTimezone(),
          "A rejected patch must leave the stored timezone untouched");
    } finally {
      try {
        Apps.uninstall(appName, true);
      } catch (Exception ignored) {
      }
    }
  }

  @Test
  void test_rejectedSchedulePatchKeepsInternalAppScheduled(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = ns.prefix("keepSchedule");
    RequestOptions patchOptions =
        RequestOptions.builder().header("Content-Type", "application/json-patch+json").build();
    JobKey job = new JobKey(appName, APPS_JOB_GROUP);

    try {
      App installedApp = installScheduledInternalApp(httpClient, appName);
      Scheduler scheduler = AppScheduler.getInstance().getScheduler();
      assertTrue(
          scheduler.checkExists(job), "Installing a scheduled internal app registers its job");

      String badZonePatch =
          "[{\"op\":\"replace\",\"path\":\"/appSchedule/timezone\",\"value\":\"Mars/Olympus\"}]";
      assertThrows(
          Exception.class,
          () ->
              httpClient.executeForString(
                  HttpMethod.PATCH, "/v1/apps/" + installedApp.getId(), badZonePatch, patchOptions),
          "An unknown zone id must be rejected");
      assertTrue(
          scheduler.checkExists(job),
          "A rejected patch must leave the stored schedule running instead of unscheduling the app");
      assertEquals(
          "Europe/Tallinn",
          Apps.getByName(appName).getAppSchedule().getTimezone(),
          "A rejected patch must leave the stored timezone untouched");
    } finally {
      try {
        Apps.uninstall(appName, true);
      } catch (Exception ignored) {
      }
    }
  }

  /**
   * People read an app's configuration secrets masked, so a patch from anyone but a bot cannot copy
   * or move a configuration value into another field, where it would be returned as stored.
   */
  @Test
  void test_patchCannotCopyAValueOutOfTheAppConfiguration(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = ns.prefix("copyConfig");
    String token = Fernet.getInstance().encryptIfApplies("app-secret-" + ns.uniqueShortId());
    RequestOptions patchOptions =
        RequestOptions.builder().header("Content-Type", "application/json-patch+json").build();

    try {
      App installedApp =
          installScheduledInternalApp(httpClient, appName, new HashMap<>(Map.of("token", token)));
      String copyPatch =
          "[{\"op\":\"copy\",\"from\":\"/appConfiguration/token\",\"path\":\"/description\"}]";

      OpenMetadataException refused =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  httpClient.executeForString(
                      HttpMethod.PATCH,
                      "/v1/apps/" + installedApp.getId(),
                      copyPatch,
                      patchOptions));

      assertEquals(400, refused.getStatusCode(), refused.getMessage());
      assertNotEquals(token, Apps.getByName(appName).getDescription());
    } finally {
      try {
        Apps.uninstall(appName, true);
      } catch (Exception ignored) {
      }
    }
  }

  @Test
  void test_rejectedSchedulePutKeepsInternalAppScheduled(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = ns.prefix("keepSchedulePut");
    JobKey job = new JobKey(appName, APPS_JOB_GROUP);

    try {
      App installedApp = installScheduledInternalApp(httpClient, appName);
      Scheduler scheduler = AppScheduler.getInstance().getScheduler();
      assertTrue(
          scheduler.checkExists(job), "Installing a scheduled internal app registers its job");

      CreateApp badZone =
          new CreateApp()
              .withName(appName)
              .withAppConfiguration(installedApp.getAppConfiguration())
              .withAppSchedule(
                  new AppSchedule()
                      .withScheduleTimeline(ScheduleTimeline.CUSTOM)
                      .withCronExpression("17 4 * * *")
                      .withTimezone("Mars/Olympus"));
      assertThrows(
          Exception.class,
          () -> httpClient.execute(HttpMethod.PUT, "/v1/apps", badZone, App.class),
          "An unknown zone id must be rejected");
      assertTrue(
          scheduler.checkExists(job),
          "A rejected PUT must leave the stored schedule running instead of unscheduling the app");
      assertEquals(
          "Europe/Tallinn",
          Apps.getByName(appName).getAppSchedule().getTimezone(),
          "A rejected PUT must leave the stored timezone untouched");
    } finally {
      try {
        Apps.uninstall(appName, true);
      } catch (Exception ignored) {
      }
    }
  }

  private App installScheduledInternalApp(HttpClient httpClient, String appName) throws Exception {
    return installScheduledInternalApp(httpClient, appName, new HashMap<>());
  }

  private App installScheduledInternalApp(
      HttpClient httpClient, String appName, Map<String, Object> appConfiguration)
      throws Exception {
    CreateAppMarketPlaceDefinitionReq marketPlaceReq =
        new CreateAppMarketPlaceDefinitionReq()
            .withName(appName)
            .withDisplayName("Keep Schedule Test App")
            .withDescription("Validates that a rejected edit keeps the Quartz job")
            .withFeatures("schedule restore")
            .withDeveloper("Test Developer")
            .withDeveloperUrl("https://www.example.com")
            .withPrivacyPolicyUrl("https://www.example.com/privacy")
            .withSupportEmail("support@example.com")
            .withClassName("org.openmetadata.service.resources.apps.TestApp")
            .withAppType(AppType.Internal)
            .withScheduleType(ScheduleType.Scheduled)
            .withRuntime(new ScheduledExecutionContext().withEnabled(true))
            .withAppConfiguration(new HashMap<>())
            .withPermission(NativeAppPermission.All);
    AppMarketPlaceDefinition marketPlaceDef =
        httpClient.execute(
            HttpMethod.POST,
            "/v1/apps/marketplace",
            marketPlaceReq,
            AppMarketPlaceDefinition.class);

    CreateApp createApp =
        new CreateApp()
            .withName(marketPlaceDef.getName())
            .withAppConfiguration(appConfiguration)
            .withAppSchedule(
                new AppSchedule()
                    .withScheduleTimeline(ScheduleTimeline.CUSTOM)
                    .withCronExpression("17 4 * * *")
                    .withTimezone("Europe/Tallinn"));
    return httpClient.execute(HttpMethod.POST, "/v1/apps", createApp, App.class);
  }

  @Test
  void test_uninstallExternalApp_hardDeletesItsPipelineAndBot(TestNamespace ns) throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = ns.prefix("extUninstall");
    String pipelineFqn = "OpenMetadata." + appName;
    String botName = appName + "Bot";
    installExternalApp(httpClient, appName);
    assertNotNull(SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn));
    assertNotNull(SdkClients.adminClient().bots().getByName(botName));

    Apps.uninstall(appName, true);

    assertNotFound(() -> Apps.getByName(appName));
    assertNotFound(() -> SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn));
    assertNotFound(() -> SdkClients.adminClient().bots().getByName(botName));
    assertNotFound(
        () -> httpClient.execute(HttpMethod.GET, "/v1/users/name/" + botName, null, User.class));
  }

  @Test
  void test_uninstallExternalApp_keepsItsBotWhenThePipelineDeleteFails(TestNamespace ns)
      throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = ns.prefix("extUninstallFails");
    String pipelineFqn = "OpenMetadata." + appName;
    installExternalApp(httpClient, appName);
    IngestionPipelineRepository pipelineRepository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
    // NoopClient throws on every undeploy, so the pipeline delete fails before its rows go
    // (ADR:2026-12-18-a-direct-pipeline-delete-removes-its-runner-schedule-first).
    pipelineRepository.setPipelineServiceClient(
        new NoopClient(new PipelineServiceClientConfiguration()));
    try {
      InvalidRequestException failure =
          assertThrows(InvalidRequestException.class, () -> Apps.uninstall(appName, true));
      assertTrue(
          failure.getMessage().contains("NoopClient does not implement the delete method"),
          failure.getMessage());
    } finally {
      pipelineRepository.setPipelineServiceClient(
          PipelineServiceClientFactory.createPipelineServiceClient(null));
    }

    assertNotNull(Apps.getByName(appName, "bot").getBot(), "the app keeps its bot");
    assertNotNull(
        SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn),
        "the app keeps its pipeline");
    // Once the pipeline service is back, uninstalling the app again completes.
    Apps.uninstall(appName, true);
    assertNotFound(() -> Apps.getByName(appName));
    assertNotFound(() -> SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn));
  }

  private void installExternalApp(HttpClient httpClient, String appName) throws Exception {
    AppMarketPlaceDefinition marketPlaceDef = createExternalAppMarketplace(httpClient, appName);
    CreateApp createApp =
        new CreateApp()
            .withName(marketPlaceDef.getName())
            .withAppConfiguration(marketPlaceDef.getAppConfiguration())
            .withAppSchedule(new AppSchedule().withScheduleTimeline(ScheduleTimeline.HOURLY));
    httpClient.execute(HttpMethod.POST, "/v1/apps", createApp, App.class);
  }

  private static void assertNotFound(Executable lookup) {
    OpenMetadataException exception = assertThrows(OpenMetadataException.class, lookup);
    assertEquals(Response.Status.NOT_FOUND.getStatusCode(), exception.getStatusCode());
  }

  private AppMarketPlaceDefinition createExternalAppMarketplace(
      HttpClient httpClient, String appName) throws Exception {
    CreateAppMarketPlaceDefinitionReq req =
        new CreateAppMarketPlaceDefinitionReq()
            .withName(appName)
            .withDisplayName("External Schedule Sync Test App")
            .withDescription("Validates that appSchedule changes propagate to IngestionPipeline")
            .withFeatures("schedule sync validation")
            .withDeveloper("Test Developer")
            .withDeveloperUrl("https://www.example.com")
            .withPrivacyPolicyUrl("https://www.example.com/privacy")
            .withSupportEmail("support@example.com")
            .withClassName("org.openmetadata.service.apps.AbstractNativeApplication")
            .withSourcePythonClass("metadata.applications.example.HelloPipelines")
            .withAppType(AppType.External)
            .withScheduleType(ScheduleType.ScheduledOrManual)
            .withRuntime(new ScheduledExecutionContext().withEnabled(true))
            .withAppConfiguration(new HashMap<>())
            .withPermission(NativeAppPermission.All);

    return httpClient.execute(
        HttpMethod.POST, "/v1/apps/marketplace", req, AppMarketPlaceDefinition.class);
  }
}
