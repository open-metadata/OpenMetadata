/*
 *  Copyright 2026 Collate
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.AppsResourceIT.assertNotFound;
import static org.openmetadata.it.tests.AppsResourceIT.autoPilotInstances;
import static org.openmetadata.it.tests.AppsResourceIT.createAutoPilotTriggerCaller;
import static org.openmetadata.it.tests.AppsResourceIT.installExternalApp;
import static org.openmetadata.it.tests.AppsResourceIT.setAutoPilotConfig;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.flowable.engine.ProcessEngines;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.service.impl.asyncexecutor.AsyncExecutor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.configuration.pipelineServiceClient.PipelineServiceClientConfiguration;
import org.openmetadata.schema.api.services.ingestionPipelines.CreateIngestionPipeline;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppMarketPlaceDefinition;
import org.openmetadata.schema.entity.app.AppType;
import org.openmetadata.schema.entity.app.CreateAppMarketPlaceDefinitionReq;
import org.openmetadata.schema.entity.app.NativeAppPermission;
import org.openmetadata.schema.entity.app.ScheduleType;
import org.openmetadata.schema.entity.app.ScheduledExecutionContext;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.fluent.Apps;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.ApplicationContext;
import org.openmetadata.service.apps.bundles.autoPilot.AutoPilotApp;
import org.openmetadata.service.clients.pipeline.PipelineServiceClientFactory;
import org.openmetadata.service.clients.pipeline.noop.NoopClient;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.search.SearchRepository;

/**
 * The Apps API tests that change process-wide server objects, split out of {@link AppsResourceIT}.
 *
 * <p>One stops the workflow engine's async executor, so the AutoPilot run it starts stays at its
 * first step; every workflow on the server stops advancing meanwhile. Another replaces the
 * pipeline service client of the ingestion pipeline repository, which every pipeline deploy and
 * delete on the server goes through. The AutoPilot configuration tests change the seeded
 * AutoPilotApplication configuration, which the server reads on every service create, and assert
 * that no AutoPilot run started anywhere on the server meanwhile. None of these can be scoped to
 * one test's requests, so these tests run alone.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class AppsTriggerAndFailedUninstallIT {

  @BeforeAll
  static void setup() {
    Apps.setDefaultClient(SdkClients.adminClient());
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

  @Test
  void test_uninstallExternalApp_keepsItsBotWhenThePipelineDeleteFails(TestNamespace ns)
      throws Exception {
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    String appName = ns.prefix("extUninstallFails");
    String pipelineFqn = "OpenMetadata." + appName;
    installExternalApp(httpClient, appName);
    IngestionPipelineRepository pipelineRepository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
    // NoopClient throws on every undeploy, so the pipeline delete fails before its row is deleted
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
        "the failed delete keeps the pipeline, so it can be retried");
    // With the runner reachable again, uninstalling the app again completes.
    Apps.uninstall(appName, true);
    assertNotFound(() -> Apps.getByName(appName));
    assertNotFound(() -> SdkClients.adminClient().ingestionPipelines().getByName(pipelineFqn));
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
}
