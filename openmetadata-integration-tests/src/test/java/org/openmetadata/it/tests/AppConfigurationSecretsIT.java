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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.openmetadata.service.secrets.masker.PasswordEntityMasker.PASSWORD_MASK;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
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
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.resources.apps.PasswordTestApp;

/**
 * Every save of an app configuration with secrets, as an administrator, an editor (EditAll, but
 * neither admin nor bot) and a bot make it: a PATCH shaped as the Settings > Applications form sends
 * it, a diff of the app as read against the app with the edited configuration, and a PUT of the
 * edited configuration. People read the secrets masked and bots read them as stored
 * (ADR:2026-12-03-application-configuration-secrets-are-returned-masked-to-people).
 *
 * <p>Each test installs its own app to run only on demand, so a save never creates or removes a
 * scheduled job: installing a scheduled app removes the jobs of other apps of the same class.
 */
@Slf4j
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class AppConfigurationSecretsIT {
  private static final String SECRETS_REQUIRED = "enter its secrets again";
  private static final String NO_STORED_SECRET = "has no stored secret to keep";
  private static final RequestOptions PATCH_OPTIONS =
      RequestOptions.builder().header("Content-Type", "application/json-patch+json").build();

  enum Actor {
    ADMIN,
    EDITOR,
    BOT
  }

  enum Outcome {
    SAVED,
    SECRETS_REQUIRED,
    NO_STORED_SECRET
  }

  record Save(
      String name, UnaryOperator<Map<String, Object>> edit, Outcome editor, Outcome others) {
    Outcome outcome(Actor actor) {
      return actor == Actor.EDITOR ? editor : others;
    }

    @Override
    public String toString() {
      return name;
    }
  }

  /** The test app and the stored rows these tests write live in the embedded server only. */
  @BeforeAll
  static void embeddedServerOnly() {
    assumeFalse(OssTestServer.isExternalMode(), "Installs an app class from the server's tests");
  }

  static Stream<Save> saves() {
    return Stream.of(
        save("no change", c -> c, Outcome.SAVED),
        save("keys in another order", AppConfigurationSecretsIT::reversed, Outcome.SAVED),
        save("host changed", c -> with(c, "host", "h2"), Outcome.SECRETS_REQUIRED),
        save(
            "host changed and one secret typed again",
            c -> with(c, "host", "h2", "password", "s1"),
            Outcome.SECRETS_REQUIRED),
        save(
            "host changed and every secret typed again",
            c -> secrets(with(c, "host", "h2"), "s1", "s2", "s3"),
            Outcome.SAVED),
        save(
            "host changed and every secret new",
            c -> secrets(with(c, "host", "h2"), "n1", "n2", "n3"),
            Outcome.SAVED),
        save("only a secret changed", c -> with(c, "password", "n1"), Outcome.SAVED),
        save(
            "only a nested secret changed",
            c -> with(c, "auth", Map.of("password", "n2")),
            Outcome.SAVED),
        save(
            "only a secret in a list changed",
            c -> with(c, "replicas", List.of(Map.of("host", "r1", "password", "n3"))),
            Outcome.SAVED),
        save("a secret cleared", c -> with(c, "password", ""), Outcome.SECRETS_REQUIRED),
        save(
            "a secret cleared and the host changed",
            c -> with(c, "password", "", "host", "h2"),
            Outcome.SECRETS_REQUIRED),
        save("a secret removed", c -> without(c, "password"), Outcome.SECRETS_REQUIRED),
        save(
            "a host in a list changed",
            c -> with(c, "replicas", List.of(Map.of("host", "r2", "password", masked(c)))),
            Outcome.SECRETS_REQUIRED),
        save(
            "a secret added where none was stored",
            c -> with(c, "extra", Map.of("password", "n4")),
            Outcome.SECRETS_REQUIRED),
        new Save(
            "the mask where no secret was stored",
            c -> with(c, "extra", Map.of("password", PASSWORD_MASK)),
            Outcome.NO_STORED_SECRET,
            Outcome.NO_STORED_SECRET));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("saves")
  void aSaveOfTheConfigurationAsRead(Save save, TestNamespace ns) {
    OpenMetadataClient editor = userClient(ns, "editor", MetadataOperation.EDIT_ALL);
    String appName = install(ns, "save");
    try {
      for (Actor actor : Actor.values()) {
        OpenMetadataClient client = client(actor, editor);
        assertSave(save, actor, client, appName, true);
        assertSave(save, actor, client, appName, false);
      }
    } finally {
      uninstall(appName);
    }
  }

  /** A viewer reads the configuration masked and can change none of it. */
  @Test
  void aViewerCannotSaveTheConfiguration(TestNamespace ns) {
    OpenMetadataClient viewer = userClient(ns, "viewer", MetadataOperation.VIEW_ALL);
    String appName = install(ns, "viewer");
    try {
      App read = read(viewer, appName);
      Map<String, Object> edited = with(config(read), "host", "h2", "password", "n1");

      assertEquals(PASSWORD_MASK, config(read).get("password"));
      assertEquals(403, refusal(() -> patch(viewer, read, edited)).getStatusCode());
      assertEquals(403, refusal(() -> put(viewer, read, edited)).getStatusCode());
      assertEquals(plaintext(), storedConfig(appName));
    } finally {
      uninstall(appName);
    }
  }

  /**
   * A row stored before the app encrypted its secrets holds them in plaintext. People read them
   * masked, and an editor who types the same text again with a change saves it.
   */
  @Test
  void anEditorRetypesASecretStoredInPlaintext(TestNamespace ns) {
    OpenMetadataClient editor = userClient(ns, "editor", MetadataOperation.EDIT_ALL);
    String appName = install(ns, "plaintext");
    try {
      for (boolean patch : new boolean[] {true, false}) {
        storeInPlaintext(appName);
        App read = read(editor, appName);
        assertEquals(PASSWORD_MASK, config(read).get("password"));
        assertSecretsRequired(() -> send(editor, read, with(config(read), "host", "h2"), patch));
        assertDoesNotThrow(() -> send(editor, read, config(read), patch));

        Map<String, Object> retyped = secrets(with(config(read), "host", "h2"), "s1", "s2", "s3");
        send(editor, read, retyped, patch);

        assertEquals(with(plaintext(), "host", "h2"), storedConfig(appName));
      }
    } finally {
      uninstall(appName);
    }
  }

  /**
   * What an editor does to an installed app besides saving its configuration: change its schedule
   * as the form sends it, configure it and run it now. None of these sends the secrets, and the
   * stored configuration stays as it was.
   */
  @Test
  void anEditorSchedulesConfiguresAndRunsAnApp(TestNamespace ns) {
    assumeFalse(
        TestSuiteBootstrap.isK8sEnabled(), "App trigger not compatible with K8s pipeline backend");
    OpenMetadataClient editor =
        userClient(ns, "editor", MetadataOperation.EDIT_ALL, MetadataOperation.TRIGGER);
    String appName = install(ns, "lifecycle");
    try {
      App read = read(editor, appName);
      App rescheduled = JsonUtils.deepCopy(read, App.class);
      rescheduled.getAppSchedule().setCronExpression("23 5 * * *");
      sendPatch(editor, read, rescheduled);
      editor
          .getHttpClient()
          .executeForString(HttpMethod.POST, "/v1/apps/configure/" + appName, null);
      editor.getHttpClient().executeForString(HttpMethod.POST, "/v1/apps/trigger/" + appName, "{}");

      assertEquals("23 5 * * *", read(editor, appName).getAppSchedule().getCronExpression());
      assertEquals(plaintext(), storedConfig(appName));
    } finally {
      uninstall(appName);
    }
  }

  private static void assertSave(
      Save save, Actor actor, OpenMetadataClient client, String appName, boolean patch) {
    resetConfiguration(appName);
    App read = read(client, appName);
    Map<String, Object> edited = save.edit().apply(config(read));
    String label = save.name() + " by " + actor + (patch ? " as a PATCH" : " as a PUT");
    Outcome outcome = save.outcome(actor);
    Executable send = () -> send(client, read, edited, patch);

    switch (outcome) {
      case SAVED -> assertDoesNotThrow(send, label);
      case SECRETS_REQUIRED -> assertRefused(send, SECRETS_REQUIRED, label);
      case NO_STORED_SECRET -> assertRefused(send, NO_STORED_SECRET, label);
    }
    Map<String, Object> expected =
        outcome == Outcome.SAVED ? save.edit().apply(plaintext()) : plaintext();
    assertEquals(expected, storedConfig(appName), label);
  }

  private static void assertSecretsRequired(Executable send) {
    assertRefused(send, SECRETS_REQUIRED, "a change with a stored secret masked");
  }

  private static void assertRefused(Executable send, String message, String label) {
    OpenMetadataException refused = refusal(send);
    assertEquals(400, refused.getStatusCode(), label + ": " + refused.getMessage());
    assertTrue(refused.getMessage().contains(message), label + ": " + refused.getMessage());
  }

  private static OpenMetadataException refusal(Executable send) {
    return assertThrows(OpenMetadataException.class, send);
  }

  private static void send(
      OpenMetadataClient client, App read, Map<String, Object> edited, boolean patch) {
    if (patch) {
      patch(client, read, edited);
    } else {
      put(client, read, edited);
    }
  }

  /** What {@code AppDetails.onConfigSave} sends: the app as read, compared with the edited one. */
  private static void patch(OpenMetadataClient client, App read, Map<String, Object> edited) {
    sendPatch(client, read, JsonUtils.deepCopy(read, App.class).withAppConfiguration(edited));
  }

  private static void sendPatch(OpenMetadataClient client, App read, App edited) {
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/apps/" + read.getId(),
            JsonUtils.getJsonPatch(read, edited).toJsonArray().toString(),
            PATCH_OPTIONS);
  }

  private static void put(OpenMetadataClient client, App read, Map<String, Object> edited) {
    CreateApp create =
        new CreateApp()
            .withName(read.getName())
            .withAppConfiguration(edited)
            .withAppSchedule(read.getAppSchedule());
    client.getHttpClient().execute(HttpMethod.PUT, "/v1/apps", create, App.class);
  }

  private static App read(OpenMetadataClient client, String appName) {
    return client
        .getHttpClient()
        .execute(HttpMethod.GET, "/v1/apps/name/" + appName, null, App.class);
  }

  /** The configuration as stored, decrypted: what the bot that runs the app reads. */
  private static Map<String, Object> storedConfig(String appName) {
    return config(read(SdkClients.ingestionBotClient(), appName));
  }

  private static void resetConfiguration(String appName) {
    put(SdkClients.adminClient(), read(SdkClients.adminClient(), appName), plaintext());
  }

  private static void storeInPlaintext(String appName) {
    App stored =
        Entity.getCollectionDAO()
            .applicationDAO()
            .findEntityByName(appName)
            .withAppConfiguration(plaintext());
    Entity.getCollectionDAO().applicationDAO().update(stored);
    EntityRepository.invalidateCacheForEntity(
        Entity.APPLICATION, stored.getId(), stored.getFullyQualifiedName());
  }

  private static Map<String, Object> config(App app) {
    return JsonUtils.getMap(app.getAppConfiguration());
  }

  private static OpenMetadataClient client(Actor actor, OpenMetadataClient editor) {
    return switch (actor) {
      case ADMIN -> SdkClients.adminClient();
      case EDITOR -> editor;
      case BOT -> SdkClients.ingestionBotClient();
    };
  }

  private static String install(TestNamespace ns, String base) {
    var http = SdkClients.adminClient().getHttpClient();
    CreateAppMarketPlaceDefinitionReq definition =
        new CreateAppMarketPlaceDefinitionReq()
            .withName(ns.prefix(base))
            .withDisplayName("Configuration Secrets Test App")
            .withDescription("An app whose configuration holds secrets")
            .withFeatures("secrets")
            .withDeveloper("Test Developer")
            .withDeveloperUrl("https://www.example.com")
            .withPrivacyPolicyUrl("https://www.example.com/privacy")
            .withSupportEmail("support@example.com")
            .withClassName(PasswordTestApp.class.getName())
            .withAppType(AppType.Internal)
            .withScheduleType(ScheduleType.OnlyManual)
            .withRuntime(new ScheduledExecutionContext().withEnabled(true))
            .withAppConfiguration(new LinkedHashMap<>())
            .withPermission(NativeAppPermission.All);
    AppMarketPlaceDefinition installed =
        http.execute(
            HttpMethod.POST, "/v1/apps/marketplace", definition, AppMarketPlaceDefinition.class);
    CreateApp create =
        new CreateApp()
            .withName(installed.getName())
            .withAppConfiguration(plaintext())
            .withAppSchedule(
                new AppSchedule()
                    .withScheduleTimeline(ScheduleTimeline.CUSTOM)
                    .withCronExpression("17 4 * * *"));
    return http.execute(HttpMethod.POST, "/v1/apps", create, App.class).getName();
  }

  private static void uninstall(String appName) {
    try {
      SdkClients.adminClient()
          .getHttpClient()
          .executeForString(
              HttpMethod.DELETE, "/v1/apps/name/" + appName + "?hardDelete=true", null);
    } catch (OpenMetadataException e) {
      log.warn("Could not uninstall test app {}", appName, e);
    }
  }

  private static OpenMetadataClient userClient(
      TestNamespace ns, String base, MetadataOperation... operations) {
    OpenMetadataClient admin = SdkClients.adminClient();
    List<MetadataOperation> allowed = new ArrayList<>(List.of(operations));
    allowed.add(MetadataOperation.VIEW_ALL);
    Rule rule =
        new Rule()
            .withName(base + "Apps")
            .withEffect(Rule.Effect.ALLOW)
            .withResources(List.of(Entity.APPLICATION))
            .withOperations(allowed);
    Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.shortPrefix(base + "Policy"))
                        .withRules(List.of(rule))));
    Role role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.shortPrefix(base + "Role"))
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    User user =
        ns.trackRoot(
            Entity.USER,
            admin
                .users()
                .create(
                    new CreateUser()
                        .withName(ns.shortPrefix(base))
                        .withEmail(ns.shortPrefix(base) + "@example.com")
                        .withRoles(List.of(role.getId()))));
    return SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {});
  }

  private static Map<String, Object> plaintext() {
    Map<String, Object> config = new LinkedHashMap<>();
    config.put("host", "h1");
    config.put("password", "s1");
    config.put("auth", Map.of("password", "s2"));
    config.put("replicas", List.of(Map.of("host", "r1", "password", "s3")));
    return config;
  }

  private static Save save(String name, UnaryOperator<Map<String, Object>> edit, Outcome editor) {
    return new Save(name, edit, editor, Outcome.SAVED);
  }

  /** The replica's password as the caller read it: the mask for a person, the secret for a bot. */
  @SuppressWarnings("unchecked")
  private static Object masked(Map<String, Object> config) {
    return ((List<Map<String, Object>>) config.get("replicas")).getFirst().get("password");
  }

  private static Map<String, Object> with(Map<String, Object> config, Object... entries) {
    Map<String, Object> result = new LinkedHashMap<>(config);
    for (int i = 0; i < entries.length; i += 2) {
      result.put((String) entries[i], entries[i + 1]);
    }
    return result;
  }

  private static Map<String, Object> without(Map<String, Object> config, String key) {
    Map<String, Object> result = new LinkedHashMap<>(config);
    result.remove(key);
    return result;
  }

  private static Map<String, Object> secrets(
      Map<String, Object> config, String password, String authPassword, String replicaPassword) {
    return with(
        config,
        "password",
        password,
        "auth",
        Map.of("password", authPassword),
        "replicas",
        List.of(Map.of("host", "r1", "password", replicaPassword)));
  }

  private static Map<String, Object> reversed(Map<String, Object> config) {
    List<String> keys = new ArrayList<>(config.keySet());
    Map<String, Object> result = new LinkedHashMap<>();
    for (int i = keys.size() - 1; i >= 0; i--) {
      result.put(keys.get(i), config.get(keys.get(i)));
    }
    return result;
  }
}
