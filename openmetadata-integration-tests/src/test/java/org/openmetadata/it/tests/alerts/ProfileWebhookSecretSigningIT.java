package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.events.AlertFilteringInput;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.Argument;
import org.openmetadata.schema.entity.events.ArgumentsInput;
import org.openmetadata.schema.entity.events.Effect;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.service.Entity;

/**
 * A team's profile webhook receives its alert messages signed with its key.
 *
 * <p>Runs alone: {@link QuietAlert#settle} waits until the server-wide change event stream stops
 * moving, and {@link DirectTick} then reads one batch of that shared stream, so events other
 * classes publish meanwhile can push the fixture events out of the batch.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class ProfileWebhookSecretSigningIT {
  private static final String TABLE_FQN = "golden_service.golden_db.golden_schema.orders";
  private static final int ONE_DAY_SECONDS = 86400;

  @Test
  void aTeamWebhookStillReceivesItsMessagesSignedWithItsKey(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      String signingKey = ns.prefix("delivery-key");
      Team team =
          SdkClients.adminClient()
              .teams()
              .create(
                  new CreateTeam()
                      .withName(ns.prefix("delivery_team"))
                      .withTeamType(CreateTeam.TeamType.GROUP)
                      .withProfile(
                          ProfileWebhookSecretsIT.profileWith(
                              new Webhook()
                                  .withEndpoint(URI.create(receiver.url("/team")))
                                  .withAuthType(
                                      Map.of("type", "bearer", "secretKey", signingKey)))));
      EventSubscription alert =
          createAlert(
              ns,
              new SubscriptionDestination()
                  .withType(WEBHOOK)
                  .withCategory(SubscriptionDestination.SubscriptionCategory.TEAMS)
                  .withConfig(Map.of("receivers", List.of(team.getName()))));
      QuietAlert.settle(alert);

      FixtureEvents.insert(FixtureEvents.tableEvents());
      DirectTick.run(alert);

      Awaitility.await("the team webhook receives the alert")
          .atMost(Duration.ofSeconds(60))
          .until(() -> receiver.received().stream().anyMatch(it -> "/team".equals(it.path())));
      receiver.received().stream()
          .filter(it -> "/team".equals(it.path()))
          .forEach(
              received ->
                  assertEquals(
                      "sha256=" + CommonUtil.calculateHMAC(signingKey, received.body()),
                      headerOf(received, "X-OM-Signature")));
    }
  }

  private static String headerOf(RecordingReceiver.Received received, String name) {
    return received.headers().entrySet().stream()
        .filter(header -> header.getKey().equalsIgnoreCase(name))
        .map(Map.Entry::getValue)
        .findFirst()
        .orElse(null);
  }

  private static EventSubscription createAlert(
      TestNamespace ns, SubscriptionDestination destination) {
    ArgumentsInput onlyTheFixtureTable =
        new ArgumentsInput()
            .withName("filterByFqn")
            .withEffect(Effect.INCLUDE)
            .withArguments(
                List.of(new Argument().withName("fqnList").withInput(List.of(TABLE_FQN))));
    CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix("profile_webhook_alert"))
            .withAlertType(AlertType.NOTIFICATION)
            .withResources(List.of(Entity.TABLE))
            .withInput(new AlertFilteringInput().withFilters(List.of(onlyTheFixtureTable)))
            .withEnabled(true)
            .withBatchSize(100)
            .withPollInterval(ONE_DAY_SECONDS)
            .withDestinations(List.of(destination));
    UUID id = SdkClients.adminClient().eventSubscriptions().create(request).getId();
    return AlertFixtures.stored(id);
  }
}
