package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;
import static org.openmetadata.service.secrets.masker.PasswordEntityMasker.PASSWORD_MASK;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Profile;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.schema.type.profile.SubscriptionConfig;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.channel.DestinationSecrets;
import org.openmetadata.service.alerting.channel.ProfileWebhookSecrets;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v210.WebhookSecretsMigration;

/**
 * The 2.1.0 migration brings stored webhook configurations to the form new writes store, and a
 * second run changes nothing.
 *
 * <p>The migration reads every stored user, team and alert row that holds a webhook and rewrites
 * the ones in the old form, so it runs on a scratch database holding the server's definition of
 * those tables. Each test creates its team or alert through the API, copies the stored row in and
 * gives it the old form there; the server's own tables are only read, for this test's rows. The
 * case that stops the step on an unreadable change event lives in {@link
 * WebhookSecretsMigrationStoppedStepIT}.
 */
@ExtendWith(TestNamespaceExtension.class)
class WebhookSecretsMigrationIT {
  static final String TEAMS = "team_entity";
  static final String ALERTS = "event_subscription_entity";
  private static final String VERSION = "2.1.0";

  @Test
  void legacyProfileWebhookSecretsAreEncryptedWhereStoredAndMaskedInEvents(TestNamespace ns) {
    String secret = ns.prefix("legacy-team-secret");
    String endpoint = "https://hooks.example.com/" + ns.shortPrefix();
    Team team = createTeam(ns, "legacy_team");
    Profile legacy = legacyProfile(endpoint, secret);
    UUID eventId = UUID.randomUUID();

    withMigrationTables(
        handle -> {
          Team stored = copyTeam(handle, team);
          writeJson(
              handle,
              TEAMS,
              team.getId(),
              JsonUtils.pojoToJson(
                  stored.withProfile(legacy).withChangeDescription(profileChange(legacy))));
          insertVersion(handle, team.getId(), JsonUtils.pojoToJson(stored.withVersion(0.05)));
          insertChangeEvent(
              handle,
              JsonUtils.pojoToJson(
                  new ChangeEvent()
                      .withId(eventId)
                      .withEventType(EventType.ENTITY_UPDATED)
                      .withEntityType(Entity.TEAM)
                      .withEntityId(team.getId())
                      .withUserName("admin")
                      .withTimestamp(System.currentTimeMillis())
                      .withChangeDescription(profileChange(legacy))
                      .withEntity(JsonUtils.pojoToJson(stored))));

          runProfileStep(handle);
          String rowAfterOneRun = readJson(handle, TEAMS, team.getId());
          runProfileStep(handle);

          assertEquals(rowAfterOneRun, readJson(handle, TEAMS, team.getId()));
          JsonNode row = JsonUtils.readTree(rowAfterOneRun);
          assertEquals(secret, openedProfileValue(row, "/authType/clientSecret"));
          assertEquals(endpoint, openedProfileValue(row, "/endpoint"));
          String recorded = row.at("/changeDescription/fieldsUpdated/0/newValue").asText();
          assertFalse(recorded.contains(secret), recorded);
          assertTrue(recorded.contains(PASSWORD_MASK), recorded);
          String version = version(handle, team.getId());
          assertFalse(version.contains(secret), version);
          assertFalse(version.contains(endpoint), version);
          String event = changeEventJson(handle);
          assertFalse(event.contains(secret), event);
          assertFalse(event.contains(endpoint), event);
          assertTrue(event.contains(PASSWORD_MASK), event);
        });
  }

  @Test
  void legacyAlertDestinationSecretsAreEncrypted(TestNamespace ns) {
    EventSubscription alert =
        AlertFixtures.tableAlert(
            ns,
            "legacy_alert",
            null,
            List.of(AlertFixtures.external(WEBHOOK, "https://hooks.example.com/legacy")));
    String secret = ns.prefix("legacy-alert-key");

    withMigrationTables(
        handle -> {
          EventSubscription legacy = copyAlert(handle, alert.getId());
          legacy
              .getDestinations()
              .getFirst()
              .withConfig(
                  Map.of(
                      "endpoint",
                      "https://hooks.example.com/legacy",
                      "authType",
                      Map.of("type", "bearer", "secretKey", secret)));
          writeAlert(handle, legacy);

          runAlertStep(handle);

          SubscriptionDestination stored =
              storedAlert(handle, alert.getId()).getDestinations().getFirst();
          assertEquals(secret, openedDestinationValue(stored, "/authType/secretKey"));
          assertEquals(
              "https://hooks.example.com/legacy", openedDestinationValue(stored, "/endpoint"));
        });
  }

  /**
   * The bearer and OAuth2 credentials releases before 2.1 encrypted stay as stored and still
   * decrypt, wherever else the same value is stored. Every other value, which those releases sent as
   * stored, is encrypted as it is and sent as it was. The step runs once: a second run for the same
   * version changes nothing. The destinations stay enabled.
   */
  @Test
  void credentialsStayAsStoredAndEveryOtherValueIsEncryptedAsItIs(TestNamespace ns) {
    String signingKey = Fernet.getInstance().encrypt(ns.prefix("signing-key"));
    String clientSecret = Fernet.getInstance().encrypt(ns.prefix("client-secret"));
    String storedTwice = Fernet.getInstance().encrypt(ns.prefix("a value stored twice"));
    String header = ns.prefix("a header value");
    String headerReadingAsCiphertext = Fernet.getInstance().encrypt(ns.prefix("a header"));
    EventSubscription alert =
        AlertFixtures.tableAlert(
            ns,
            "legacy_ciphertext",
            null,
            List.of(
                AlertFixtures.external(WEBHOOK, "https://hooks.example.com/signed"),
                AlertFixtures.external(WEBHOOK, "https://hooks.example.com/oauth"),
                AlertFixtures.external(WEBHOOK, "https://hooks.example.com/twice"),
                AlertFixtures.external(WEBHOOK, "https://hooks.example.com/header"),
                AlertFixtures.external(WEBHOOK, "https://hooks.example.com/as-stored")));
    EventSubscription another =
        AlertFixtures.tableAlert(
            ns,
            "holds_the_same_value",
            null,
            List.of(AlertFixtures.external(WEBHOOK, "https://hooks.example.com/another")));

    withMigrationTables(
        handle -> {
          EventSubscription legacy = copyAlert(handle, alert.getId());
          List<SubscriptionDestination> destinations = legacy.getDestinations();
          destinations
              .get(0)
              .withConfig(
                  legacyConfig("signed", Map.of("type", "bearer", "secretKey", signingKey)));
          destinations.get(1).withConfig(legacyConfig("oauth", oauth2(clientSecret)));
          destinations.get(2).withConfig(legacyConfig("twice", oauth2(storedTwice)));
          destinations
              .get(3)
              .withConfig(
                  Map.of(
                      "endpoint",
                      "https://hooks.example.com/header",
                      "headers",
                      Map.of("Authorization", header)));
          destinations
              .get(4)
              .withConfig(
                  Map.of(
                      "endpoint",
                      "https://hooks.example.com/as-stored",
                      "headers",
                      Map.of("Authorization", headerReadingAsCiphertext)));
          writeAlert(handle, legacy);
          EventSubscription anotherLegacy = copyAlert(handle, another.getId());
          anotherLegacy
              .getDestinations()
              .getFirst()
              .withConfig(legacyConfig("another", oauth2(storedTwice)));
          writeAlert(handle, anotherLegacy);

          runAlertStep(handle);
          String rowAfterOneRun = JsonUtils.pojoToJson(storedAlert(handle, alert.getId()));
          runAlertStep(handle);

          EventSubscription stored = storedAlert(handle, alert.getId());
          assertEquals(rowAfterOneRun, JsonUtils.pojoToJson(stored));
          List<SubscriptionDestination> upgraded = stored.getDestinations();
          assertEquals(signingKey, storedValue(upgraded.get(0), "/authType/secretKey"));
          assertEquals(clientSecret, storedValue(upgraded.get(1), "/authType/clientSecret"));
          assertEquals(storedTwice, storedValue(upgraded.get(2), "/authType/clientSecret"));
          assertEquals(
              ns.prefix("signing-key"),
              openedDestinationValue(upgraded.get(0), "/authType/secretKey"));
          assertEquals(
              ns.prefix("client-secret"),
              openedDestinationValue(upgraded.get(1), "/authType/clientSecret"));
          SubscriptionDestination anotherCopy =
              storedAlert(handle, another.getId()).getDestinations().getFirst();
          assertEquals(
              ns.prefix("a value stored twice"),
              openedDestinationValue(anotherCopy, "/authType/clientSecret"));
          assertEquals(header, openedDestinationValue(upgraded.get(3), "/headers/Authorization"));
          assertEquals(
              headerReadingAsCiphertext,
              openedDestinationValue(upgraded.get(4), "/headers/Authorization"));
          assertTrue(upgraded.stream().allMatch(SubscriptionDestination::getEnabled));
        });
  }

  // A profile webhook value releases before 2.1 sent as stored is still sent as it was.
  @Test
  void aProfileWebhookValueIsEncryptedAsItIsStored(TestNamespace ns) {
    Team team = createTeam(ns, "legacy_cipher_team");
    String secret = ns.prefix("entered-secret");
    String header = Fernet.getInstance().encrypt(ns.prefix("a header value"));
    Profile legacy = legacyProfile("https://hooks.example.com/" + ns.shortPrefix(), secret);
    legacy
        .getSubscription()
        .withSlack(
            new Webhook()
                .withEndpoint(URI.create("https://hooks.example.com/slack"))
                .withHeaders(Map.of("Authorization", header)));

    withMigrationTables(
        handle -> {
          Team stored = copyTeam(handle, team);
          writeJson(handle, TEAMS, team.getId(), JsonUtils.pojoToJson(stored.withProfile(legacy)));

          runProfileStep(handle);

          JsonNode row = JsonUtils.readTree(readJson(handle, TEAMS, team.getId()));
          assertEquals(secret, openedProfileValue(row, "/authType/clientSecret"));
          Profile sendable =
              ProfileWebhookSecrets.decrypted(
                  "a team", JsonUtils.treeToValue(row.path("profile"), Profile.class));
          assertEquals(
              header, sendable.getSubscription().getSlack().getHeaders().get("Authorization"));
        });
  }

  /** A scratch database holding the tables the steps read and write, and their markers. */
  static void withMigrationTables(Consumer<Handle> body) {
    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(
              handle,
              "user_entity",
              TEAMS,
              ALERTS,
              "entity_extension",
              "change_event",
              "SERVER_MIGRATION_SQL_LOGS");
          body.accept(handle);
        });
  }

  static Team createTeam(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .teams()
        .create(new CreateTeam().withName(ns.prefix(name)).withTeamType(CreateTeam.TeamType.GROUP));
  }

  /** Copies the team row the server stored into the scratch database, and returns it. */
  static Team copyTeam(Handle handle, Team team) {
    ScratchTables.copyRows(handle, TEAMS, "id", List.of(team.getId().toString()));
    return JsonUtils.readValue(readJson(handle, TEAMS, team.getId()), Team.class);
  }

  private static EventSubscription copyAlert(Handle handle, UUID alertId) {
    ScratchTables.copyRows(handle, ALERTS, "id", List.of(alertId.toString()));
    return storedAlert(handle, alertId);
  }

  private static EventSubscription storedAlert(Handle handle, UUID alertId) {
    return JsonUtils.readValue(readJson(handle, ALERTS, alertId), EventSubscription.class);
  }

  private static void writeAlert(Handle handle, EventSubscription alert) {
    writeJson(handle, ALERTS, alert.getId(), JsonUtils.pojoToJson(alert));
  }

  static String readJson(Handle handle, String table, UUID id) {
    return handle
        .createQuery("SELECT json FROM " + table + " WHERE id = :id")
        .bind("id", id.toString())
        .mapTo(String.class)
        .one();
  }

  static void writeJson(Handle handle, String table, UUID id, String json) {
    handle
        .createUpdate("UPDATE " + table + " SET json = " + jsonValue() + " WHERE id = :id")
        .bind("id", id.toString())
        .bind("json", json)
        .execute();
  }

  private static void insertVersion(Handle handle, UUID id, String json) {
    handle
        .createUpdate(
            "INSERT INTO entity_extension (id, extension, jsonSchema, json)"
                + " VALUES (:id, :extension, :entityType, "
                + jsonValue()
                + ")")
        .bind("id", id.toString())
        .bind("extension", "team.version.0.05")
        .bind("entityType", Entity.TEAM)
        .bind("json", json)
        .execute();
  }

  private static String version(Handle handle, UUID id) {
    return handle
        .createQuery("SELECT json FROM entity_extension WHERE id = :id AND extension = :extension")
        .bind("id", id.toString())
        .bind("extension", "team.version.0.05")
        .mapTo(String.class)
        .one();
  }

  /** Inserts a change event as releases before 2.1 stored it: the event DAO of 2.1 masks it. */
  static void insertChangeEvent(Handle handle, String json) {
    handle
        .createUpdate("INSERT INTO change_event (json) VALUES (" + jsonValue() + ")")
        .bind("json", json)
        .execute();
  }

  // The scratch database holds only the change event this test inserted.
  private static String changeEventJson(Handle handle) {
    return handle.createQuery("SELECT json FROM change_event").mapTo(String.class).one();
  }

  static void runAlertStep(Handle handle) {
    WebhookSecretsMigration.encryptAlertDestinationSecrets(
        handle, VERSION, ScratchDatabase.dialect());
  }

  static void runProfileStep(Handle handle) {
    WebhookSecretsMigration.encryptProfileWebhookSecrets(
        handle, VERSION, ScratchDatabase.dialect());
  }

  private static String jsonValue() {
    return ScratchDatabase.dialect() == ConnectionType.POSTGRES ? "CAST(:json AS JSONB)" : ":json";
  }

  private static Map<String, Object> oauth2(String clientSecret) {
    return Map.of(
        "type",
        "oauth2",
        "tokenUrl",
        "https://login.example.com/token",
        "clientId",
        "client",
        "clientSecret",
        clientSecret);
  }

  private static String storedValue(SubscriptionDestination stored, String field) {
    return JsonUtils.valueToTree(stored.getConfig()).at(field).asText();
  }

  private static Map<String, Object> legacyConfig(String path, Map<String, Object> authType) {
    return Map.of("endpoint", "https://hooks.example.com/" + path, "authType", authType);
  }

  static Profile legacyProfile(String endpoint, String secret) {
    return new Profile()
        .withSubscription(
            new SubscriptionConfig()
                .withGeneric(
                    new Webhook()
                        .withEndpoint(URI.create(endpoint))
                        .withAuthType(
                            Map.of(
                                "type",
                                "oauth2",
                                "tokenUrl",
                                "https://login.example.com/token",
                                "clientId",
                                "client",
                                "clientSecret",
                                secret))));
  }

  private static ChangeDescription profileChange(Profile profile) {
    return new ChangeDescription()
        .withPreviousVersion(0.1)
        .withFieldsUpdated(
            List.of(
                new FieldChange()
                    .withName("profile")
                    .withOldValue(JsonUtils.pojoToJson(new Profile()))
                    .withNewValue(JsonUtils.pojoToJson(profile))));
  }

  private static String openedDestinationValue(SubscriptionDestination stored, String field) {
    String value = JsonUtils.valueToTree(stored.getConfig()).at(field).asText();
    assertTrue(Fernet.isTokenized(value), "not encrypted: " + value);
    return JsonUtils.valueToTree(DestinationSecrets.decrypted(stored).getConfig())
        .at(field)
        .asText();
  }

  static String openedProfileValue(JsonNode teamRow, String field) {
    String value = teamRow.at("/profile/subscription/generic" + field).asText();
    assertTrue(Fernet.isTokenized(value), "not encrypted: " + value);
    Profile profile = JsonUtils.treeToValue(teamRow.path("profile"), Profile.class);
    return JsonUtils.valueToTree(ProfileWebhookSecrets.decrypted("a team", profile))
        .at("/subscription/generic" + field)
        .asText();
  }
}
