package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.ALERTS;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.readJson;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.runAlertStep;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.withMigrationTables;
import static org.openmetadata.it.tests.alerts.WebhookSecretsMigrationIT.writeJson;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.events.AlertFilteringInput;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.Argument;
import org.openmetadata.schema.entity.events.ArgumentsInput;
import org.openmetadata.schema.entity.events.Effect;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.fernet.Fernet;

/**
 * Webhook credentials stored before the 2.1.0 data step keep sending after it. The step runs on a
 * scratch copy of this test's alert row, and the row it writes goes back to the server, which sends
 * from it.
 */
@ExtendWith(TestNamespaceExtension.class)
class WebhookSecretsUpgradeKeepsSendingIT {
  private static final String TABLE_FQN = "golden_service.golden_db.golden_schema.orders";
  private static final int ONE_DAY_SECONDS = 86400;
  private static final String SIGNATURE = "X-OM-Signature";
  private static final String OLD_SIGNING_KEY = "a signing key entered long ago";
  private static final String OLD_CLIENT_SECRET = "a client secret entered long ago";

  @Test
  void credentialsStoredBeforeTheUpgradeKeepSending(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      receiver.answer("/token", "{\"access_token\":\"the-token\",\"expires_in\":3600}");
      String header = ns.prefix("a header stored in the clear");
      EventSubscription alert =
          createAlert(
              ns,
              "upgraded",
              List.of(
                  AlertFixtures.external(WEBHOOK, receiver.url("/hook-signed")),
                  AlertFixtures.external(WEBHOOK, receiver.url("/hook-oauth"))));
      QuietAlert.awaitScheduledTickIsOver(alert);
      List<SubscriptionDestination> destinations = alert.getDestinations();
      destinations
          .get(0)
          .withConfig(
              legacyConfig(
                  receiver,
                  "/hook-signed",
                  Map.of(
                      "headers",
                      Map.of("X-Header", header),
                      "authType",
                      bearer(Fernet.getInstance().encrypt(OLD_SIGNING_KEY)))));
      destinations
          .get(1)
          .withConfig(
              legacyConfig(
                  receiver,
                  "/hook-oauth",
                  Map.of(
                      "authType",
                      oauth2(
                          receiver,
                          Fernet.getInstance().encrypt(uniqueClientId()),
                          Fernet.getInstance().encrypt(OLD_CLIENT_SECRET)))));

      EventSubscription upgraded = AlertFixtures.writeBehindTheServer(upgradedOnScratch(alert));
      DirectTick.runUntilPast(upgraded, FixtureEvents.insert(FixtureEvents.tableEvents()));

      List<RecordingReceiver.Received> sends = receiver.received();
      assertFalse(sendsTo(sends, "/hook-signed").isEmpty(), "the signing key still signs");
      assertTrue(
          sendsTo(sends, "/hook-signed").stream()
              .allMatch(
                  send ->
                      signedWith(send, OLD_SIGNING_KEY)
                          && header.equals(headerOf(send, "X-Header"))));
      assertTrue(
          sendsTo(sends, "/token").stream().anyMatch(send -> carries(send, OLD_CLIENT_SECRET)),
          "the OAuth2 client secret is still sent to its token URL");
      assertFalse(sendsTo(sends, "/hook-oauth").isEmpty());
      assertTrue(upgraded.getDestinations().stream().allMatch(SubscriptionDestination::getEnabled));
    }
  }

  private static List<RecordingReceiver.Received> sendsTo(
      List<RecordingReceiver.Received> sends, String path) {
    return sends.stream().filter(send -> path.equals(send.path())).toList();
  }

  private static boolean carries(RecordingReceiver.Received send, String value) {
    return URLDecoder.decode(send.body(), StandardCharsets.UTF_8).contains(value)
        || send.headers().values().stream().anyMatch(header -> header.contains(value));
  }

  private static boolean signedWith(RecordingReceiver.Received send, String key) {
    return ("sha256=" + CommonUtil.calculateHMAC(key, send.body()))
        .equals(headerOf(send, SIGNATURE));
  }

  private static String headerOf(RecordingReceiver.Received send, String name) {
    return send.headers().entrySet().stream()
        .filter(header -> header.getKey().equalsIgnoreCase(name))
        .map(Map.Entry::getValue)
        .findFirst()
        .orElse(null);
  }

  // The token cache is keyed by token URL and client id, so each test uses its own client id.
  private static String uniqueClientId() {
    return "client-" + UUID.randomUUID();
  }

  private static Map<String, Object> legacyConfig(
      RecordingReceiver receiver, String path, Map<String, Object> config) {
    Map<String, Object> withEndpoint = new LinkedHashMap<>(config);
    withEndpoint.put("endpoint", receiver.url(path));
    return withEndpoint;
  }

  private static Map<String, Object> bearer(String signingKey) {
    return Map.of("type", "bearer", "secretKey", signingKey);
  }

  private static Map<String, Object> oauth2(
      RecordingReceiver receiver, String clientId, String clientSecret) {
    return Map.of(
        "type",
        "oauth2",
        "tokenUrl",
        receiver.url("/token"),
        "clientId",
        clientId,
        "clientSecret",
        clientSecret);
  }

  private static EventSubscription createAlert(
      TestNamespace ns, String name, List<SubscriptionDestination> destinations) {
    ArgumentsInput onlyTheFixtureTable =
        new ArgumentsInput()
            .withName("filterByFqn")
            .withEffect(Effect.INCLUDE)
            .withArguments(
                List.of(new Argument().withName("fqnList").withInput(List.of(TABLE_FQN))));
    CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix(name))
            .withAlertType(AlertType.NOTIFICATION)
            .withResources(List.of(Entity.TABLE))
            .withInput(new AlertFilteringInput().withFilters(List.of(onlyTheFixtureTable)))
            .withEnabled(true)
            .withBatchSize(100)
            .withPollInterval(ONE_DAY_SECONDS)
            .withDestinations(destinations);
    UUID id = SdkClients.adminClient().eventSubscriptions().create(request).getId();
    return AlertFixtures.stored(id);
  }

  // The 2.1.0 alert step, run on a scratch copy of the alert's row given its legacy destinations.
  private static EventSubscription upgradedOnScratch(EventSubscription legacy) {
    AtomicReference<String> upgraded = new AtomicReference<>();
    withMigrationTables(
        handle -> {
          ScratchTables.copyRows(handle, ALERTS, "id", List.of(legacy.getId().toString()));
          writeJson(handle, ALERTS, legacy.getId(), JsonUtils.pojoToJson(legacy));
          runAlertStep(handle);
          upgraded.set(readJson(handle, ALERTS, legacy.getId()));
        });
    return JsonUtils.readValue(upgraded.get(), EventSubscription.class);
  }
}
