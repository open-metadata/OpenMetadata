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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import jakarta.ws.rs.core.Response;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppMarketPlaceDefinition;
import org.openmetadata.schema.entity.app.AppSchedule;
import org.openmetadata.schema.entity.app.AppType;
import org.openmetadata.schema.entity.app.CreateApp;
import org.openmetadata.schema.entity.app.CreateAppMarketPlaceDefinitionReq;
import org.openmetadata.schema.entity.app.NativeAppPermission;
import org.openmetadata.schema.entity.app.ScheduleTimeline;
import org.openmetadata.schema.entity.app.ScheduleType;
import org.openmetadata.schema.entity.app.ScheduledExecutionContext;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.AbstractNativeApplication;
import org.openmetadata.service.apps.scheduler.AppScheduler;
import org.openmetadata.service.exception.AppException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.search.SearchRepository;
import org.quartz.CronTrigger;
import org.quartz.SchedulerException;
import org.quartz.TriggerKey;

/**
 * Installing and removing an app changes the job store shared by every app, so this class runs
 * alone, as {@link AppsResourceIT} does.
 */
@Execution(ExecutionMode.SAME_THREAD)
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class AppConfigurationSaveCheckIT {
  @Test
  void patchByIdWithARefusedConfigurationStoresNothing(TestNamespace ns) throws Exception {
    assumeEmbeddedServer();
    String name = createCheckedDefinition(ns);
    App app = createCheckedApp(name, 100);
    try {
      OpenMetadataException refused =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  patch(
                      SdkClients.adminClient(), "/v1/apps/" + app.getId(), batchSizePatch("many")));

      assertRefused(refused);
      assertStoredUnchanged(name);
    } finally {
      uninstall(name);
    }
  }

  @Test
  void patchByNameWithARefusedConfigurationStoresNothing(TestNamespace ns) throws Exception {
    assumeEmbeddedServer();
    String name = createCheckedDefinition(ns);
    createCheckedApp(name, 100);
    try {
      OpenMetadataException refused =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  patch(SdkClients.adminClient(), "/v1/apps/name/" + name, batchSizePatch("many")));

      assertRefused(refused);
      assertStoredUnchanged(name);
    } finally {
      uninstall(name);
    }
  }

  @Test
  void moveOutOfTheConfigurationIsChecked(TestNamespace ns) throws Exception {
    assumeEmbeddedServer();
    String name = createCheckedDefinition(ns);
    App app = createCheckedApp(name, 100);
    try {
      String move =
          "[{\"op\":\"move\",\"from\":\"/appConfiguration/batchSize\",\"path\":\"/description\"}]";

      OpenMetadataException refused =
          assertThrows(
              OpenMetadataException.class,
              () -> patch(SdkClients.adminClient(), "/v1/apps/" + app.getId(), move));

      assertRefused(refused);
      assertStoredUnchanged(name);
    } finally {
      uninstall(name);
    }
  }

  @Test
  void aCallerWithoutEditRightsIsRefusedBeforeTheConfigurationIsChecked(TestNamespace ns)
      throws Exception {
    assumeEmbeddedServer();
    String name = createCheckedDefinition(ns);
    App app = createCheckedApp(name, 100);
    UserTestFactory.getDataConsumer(ns);
    try {
      OpenMetadataException forbidden =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  patch(
                      SdkClients.dataConsumerClient(),
                      "/v1/apps/" + app.getId(),
                      batchSizePatch("many")));

      assertEquals(403, forbidden.getStatusCode(), forbidden.getMessage());
      assertStoredUnchanged(name);
    } finally {
      uninstall(name);
    }
  }

  @Test
  void putWithARefusedConfigurationStoresNothingAndKeepsTheSchedule(TestNamespace ns)
      throws Exception {
    assumeEmbeddedServer();
    String name = createCheckedDefinition(ns);
    createCheckedApp(name, 100);
    try {
      CreateApp replacement =
          checkedRequest(name, "many").withAppSchedule(schedule(ScheduleTimeline.MONTHLY));

      OpenMetadataException refused =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  SdkClients.adminClient()
                      .getHttpClient()
                      .execute(HttpMethod.PUT, "/v1/apps", replacement, App.class));

      assertRefused(refused);
      assertStoredUnchanged(name);
    } finally {
      uninstall(name);
    }
  }

  @Test
  void postWithARefusedConfigurationStoresNoApp(TestNamespace ns) throws Exception {
    assumeEmbeddedServer();
    String name = createCheckedDefinition(ns);
    try {
      OpenMetadataException refused =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  SdkClients.adminClient()
                      .getHttpClient()
                      .execute(
                          HttpMethod.POST, "/v1/apps", checkedRequest(name, "many"), App.class));

      assertRefused(refused);
      OpenMetadataException missing =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  SdkClients.adminClient()
                      .getHttpClient()
                      .execute(HttpMethod.GET, "/v1/apps/name/" + name, null, App.class));
      assertEquals(404, missing.getStatusCode(), missing.getMessage());
      assertNull(scheduledTrigger(name));
    } finally {
      uninstallIfPresent(name);
    }
  }

  @Test
  void anAcceptedConfigurationIsStoredAndTheAppIsRescheduled(TestNamespace ns) throws Exception {
    assumeEmbeddedServer();
    String name = createCheckedDefinition(ns);
    App app = createCheckedApp(name, 100);
    try {
      patch(
          SdkClients.adminClient(),
          "/v1/apps/" + app.getId(),
          "[{\"op\":\"replace\",\"path\":\"/appConfiguration/batchSize\",\"value\":250},"
              + "{\"op\":\"replace\",\"path\":\"/appSchedule/scheduleTimeline\","
              + "\"value\":\"Monthly\"}]");

      App stored = getApp(name);
      assertEquals(Map.of("batchSize", 250), stored.getAppConfiguration());
      assertEquals(ScheduleTimeline.MONTHLY, stored.getAppSchedule().getScheduleTimeline());
      assertEquals("0 0 0 1 * ?", scheduledTrigger(name).getCronExpression());
    } finally {
      uninstall(name);
    }
  }

  private static void assumeEmbeddedServer() {
    assumeFalse(OssTestServer.isExternalMode(), "Reads the scheduler inside the embedded server");
  }

  private static String createCheckedDefinition(TestNamespace ns) {
    String name = ns.shortPrefix() + "Config" + UUID.randomUUID().toString().substring(0, 6);
    AppMarketPlaceDefinition definition =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/apps/marketplace",
                new CreateAppMarketPlaceDefinitionReq()
                    .withName(name)
                    .withDisplayName("Configuration Test")
                    .withDescription("Configuration check before save")
                    .withFeatures("configuration")
                    .withDeveloper("Test Developer")
                    .withDeveloperUrl("https://www.example.com")
                    .withPrivacyPolicyUrl("https://www.example.com/privacy")
                    .withSupportEmail("support@example.com")
                    .withClassName(CheckedConfigurationApp.class.getName())
                    .withAppType(AppType.Internal)
                    .withScheduleType(ScheduleType.Scheduled)
                    .withRuntime(new ScheduledExecutionContext().withEnabled(true))
                    .withAppConfiguration(Map.of())
                    .withPermission(NativeAppPermission.All),
                AppMarketPlaceDefinition.class);
    ns.trackRoot(Entity.APP_MARKET_PLACE_DEF, definition);
    return name;
  }

  private static CreateApp checkedRequest(String name, Object batchSize) {
    return new CreateApp()
        .withName(name)
        .withAppConfiguration(Map.of("batchSize", batchSize))
        .withAppSchedule(schedule(ScheduleTimeline.HOURLY));
  }

  private static AppSchedule schedule(ScheduleTimeline timeline) {
    return new AppSchedule().withScheduleTimeline(timeline);
  }

  private static App createCheckedApp(String name, Object batchSize) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.POST, "/v1/apps", checkedRequest(name, batchSize), App.class);
  }

  private static String batchSizePatch(String value) {
    return "[{\"op\":\"replace\",\"path\":\"/appConfiguration/batchSize\",\"value\":\""
        + value
        + "\"}]";
  }

  private static void patch(OpenMetadataClient client, String path, String body) {
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            path,
            body,
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());
  }

  private static App getApp(String name) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.GET, "/v1/apps/name/" + name, null, App.class);
  }

  private static void uninstall(String name) {
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.DELETE, "/v1/apps/name/" + name + "?hardDelete=true", null, Void.class);
  }

  private static void uninstallIfPresent(String name) {
    try {
      uninstall(name);
    } catch (OpenMetadataException absent) {
      assertEquals(404, absent.getStatusCode(), absent.getMessage());
    }
  }

  private static CronTrigger scheduledTrigger(String name) throws SchedulerException {
    return (CronTrigger)
        AppScheduler.getInstance()
            .getScheduler()
            .getTrigger(new TriggerKey(name, AppScheduler.APPS_TRIGGER_GROUP));
  }

  private static void assertRefused(OpenMetadataException refused) {
    assertEquals(400, refused.getStatusCode(), refused.getMessage());
    assertTrue(
        refused.getMessage().contains("Invalid checked configuration: batchSize must be a number"),
        refused.getMessage());
  }

  private static void assertStoredUnchanged(String name) throws SchedulerException {
    App stored = getApp(name);
    assertEquals(Map.of("batchSize", 100), stored.getAppConfiguration());
    assertEquals(ScheduleTimeline.HOURLY, stored.getAppSchedule().getScheduleTimeline());
    assertEquals("0 0 * ? * *", scheduledTrigger(name).getCronExpression());
  }

  /** An app that reads {@code batchSize} as a number and refuses any other configuration. */
  public static final class CheckedConfigurationApp extends AbstractNativeApplication {
    public CheckedConfigurationApp(CollectionDAO collectionDAO, SearchRepository searchRepository) {
      super(collectionDAO, searchRepository);
    }

    @Override
    public void validateConfigForSave(Map<String, Object> config) {
      if (!(config.get("batchSize") instanceof Number)) {
        throw AppException.byMessage(
            Response.Status.BAD_REQUEST,
            "Invalid checked configuration: batchSize must be a number");
      }
    }
  }
}
