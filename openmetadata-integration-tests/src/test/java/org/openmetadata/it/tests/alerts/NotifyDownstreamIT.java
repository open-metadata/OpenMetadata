package org.openmetadata.it.tests.alerts;

import org.openmetadata.it.util.SharedResourceLocks;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionCategory.OWNERS;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.alerts.AlertTrail;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.events.AlertFilteringInput;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.Argument;
import org.openmetadata.schema.entity.events.ArgumentsInput;
import org.openmetadata.schema.entity.events.Effect;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FailedEventResponse;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Profile;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.schema.type.profile.SubscriptionConfig;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * Notify Downstream on an alert for a data asset: lineage runs first to second to third, each table
 * owned by a team reached through the webhook on its profile. The server's runtime sends the
 * alert, which lets through only the tables of the test's own schema; each test waits until the
 * event it made is on record, so every send of it is done before it counts who was reached.
 */
@ExtendWith(TestNamespaceExtension.class)
@ResourceLock(value = SharedResourceLocks.WEBHOOK_SECRETS_MIGRATION, mode = ResourceAccessMode.READ)
class NotifyDownstreamIT {

  private static final int ONE_DAY_SECONDS = 86400;
  private static final Duration ON_RECORD_WITHIN = Duration.ofSeconds(90);

  private record Chain(String schemaFqn, Table first, Table second, Table third) {}

  @Test
  void reachesTheOwnersOfEveryTableDownstream(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      Chain chain = chain(ns, receiver);
      EventSubscription alert = ownersAlert(ns, chain, "all_the_way", true, null);

      String marker = change(chain.first());
      awaitOnRecord(alert, event -> describedAs(event, marker));

      assertEquals(
          Set.of("/first", "/second", "/third"),
          pathsReached(receiver, send -> send.body().contains(marker)),
          "the owners of the changed table and of every table downstream");
    }
  }

  @Test
  void depthLimitsHowFarDownstreamItReaches(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      Chain chain = chain(ns, receiver);
      EventSubscription alert = ownersAlert(ns, chain, "one_step", true, 1);

      String marker = change(chain.first());
      awaitOnRecord(alert, event -> describedAs(event, marker));

      assertEquals(
          Set.of("/first", "/second"),
          pathsReached(receiver, send -> send.body().contains(marker)),
          "the owners of the changed table and of one step downstream");
    }
  }

  @Test
  void turnedOffReachesOnlyTheOwnersOfTheChangedTable(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      Chain chain = chain(ns, receiver);
      EventSubscription alert = ownersAlert(ns, chain, "off", false, null);

      String marker = change(chain.first());
      awaitOnRecord(alert, event -> describedAs(event, marker));

      assertEquals(
          Set.of("/first"),
          pathsReached(receiver, send -> send.body().contains(marker)),
          "only the owners of the changed table");
    }
  }

  @Test
  void aSoftDeletedTableStillReachesItsDownstreamOwners(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      Chain chain = chain(ns, receiver);
      EventSubscription alert = ownersAlert(ns, chain, "soft_delete", true, 1);
      UUID first = chain.first().getId();

      SdkClients.adminClient().tables().delete(first.toString());
      awaitOnRecord(alert, event -> softDeleteOf(event, first));

      assertEquals(
          Set.of("/first", "/second"),
          pathsReached(receiver, send -> softDeleteSentAbout(send, first)),
          "the owners of the deleted table and of one step downstream");
      assertEquals(
          0L,
          AlertTrail.eventsRecord(alert.getId()).getFailedEventsCount(),
          "no event of the alert failed");
    }
  }

  // Waits until a turn of the alert committed the event: it is on record as delivered or failed.
  private static void awaitOnRecord(EventSubscription alert, Predicate<ChangeEvent> isTheEvent) {
    Awaitility.await("the event on record for alert " + alert.getName())
        .atMost(ON_RECORD_WITHIN)
        .pollInterval(Duration.ofMillis(500))
        .until(
            () ->
                Stream.concat(
                        AlertTrail.delivered(alert.getId()).stream(),
                        AlertTrail.failures(alert.getId()).stream()
                            .map(FailedEventResponse::getChangeEvent))
                    .anyMatch(event -> event != null && isTheEvent.test(event)));
  }

  private static boolean describedAs(ChangeEvent event, String marker) {
    return JsonUtils.pojoToJson(event).contains(marker);
  }

  private static boolean softDeleteOf(ChangeEvent event, UUID tableId) {
    return EventType.ENTITY_SOFT_DELETED == event.getEventType()
        && tableId.equals(event.getEntityId());
  }

  private static boolean softDeleteSentAbout(RecordingReceiver.Received send, UUID tableId) {
    JsonNode body = JsonUtils.readTree(send.body());
    return tableId.toString().equals(body.path("entityId").asText())
        && EventType.ENTITY_SOFT_DELETED.value().equals(body.path("eventType").asText());
  }

  private static Set<String> pathsReached(
      RecordingReceiver receiver, Predicate<RecordingReceiver.Received> aboutTheEvent) {
    return receiver.received().stream()
        .filter(aboutTheEvent)
        .map(RecordingReceiver.Received::path)
        .collect(Collectors.toSet());
  }

  // A description no other change carries, so the sends of this change can be told apart.
  private static String change(Table table) {
    String marker = "changed " + UUID.randomUUID();
    table.setDescription(marker);
    SdkClients.adminClient().tables().update(table.getId().toString(), table);
    return marker;
  }

  private static Chain chain(TestNamespace ns, RecordingReceiver receiver) {
    String id = ns.uniqueShortId();
    DatabaseService service = DatabaseServiceTestFactory.createPostgresWithName("sv" + id, ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimpleWithName("sc" + id, ns, service);
    String schemaFqn = schema.getFullyQualifiedName();
    Table first = ownedTable(ns, schemaFqn, "first", receiver);
    Table second = ownedTable(ns, schemaFqn, "second", receiver);
    Table third = ownedTable(ns, schemaFqn, "third", receiver);
    lineage(first, second);
    lineage(second, third);
    return new Chain(schemaFqn, first, second, third);
  }

  private static Table ownedTable(
      TestNamespace ns, String schemaFqn, String name, RecordingReceiver receiver) {
    String unique = name + ns.uniqueShortId();
    Team owner = teamReachedAt(unique, receiver.url("/" + name));
    Table table = TableTestFactory.createSimpleWithName(unique, ns, schemaFqn);
    table.setOwners(List.of(owner.getEntityReference()));
    return SdkClients.adminClient().tables().update(table.getId().toString(), table);
  }

  private static Team teamReachedAt(String name, String endpoint) {
    Profile profile =
        new Profile()
            .withSubscription(
                new SubscriptionConfig()
                    .withGeneric(new Webhook().withEndpoint(URI.create(endpoint))));
    return SdkClients.adminClient()
        .teams()
        .create(
            new CreateTeam()
                .withName(name)
                .withTeamType(CreateTeam.TeamType.GROUP)
                .withProfile(profile));
  }

  private static void lineage(Table from, Table to) {
    EntitiesEdge edge =
        new EntitiesEdge().withFromEntity(reference(from)).withToEntity(reference(to));
    SdkClients.adminClient().lineage().addLineage(new AddLineage().withEdge(edge));
  }

  private static EntityReference reference(Table table) {
    return new EntityReference().withId(table.getId()).withType(Entity.TABLE);
  }

  private static EventSubscription ownersAlert(
      TestNamespace ns, Chain chain, String name, boolean notifyDownstream, Integer depth) {
    ArgumentsInput onlyTheChain =
        new ArgumentsInput()
            .withName("filterByFqn")
            .withEffect(Effect.INCLUDE)
            .withArguments(
                List.of(new Argument().withName("fqnList").withInput(List.of(chain.schemaFqn()))));
    CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix(name))
            .withAlertType(AlertType.NOTIFICATION)
            .withResources(List.of(Entity.TABLE))
            .withInput(new AlertFilteringInput().withFilters(List.of(onlyTheChain)))
            .withEnabled(true)
            .withBatchSize(100)
            .withPollInterval(ONE_DAY_SECONDS)
            .withDestinations(
                List.of(
                    new SubscriptionDestination()
                        .withType(WEBHOOK)
                        .withCategory(OWNERS)
                        .withNotifyDownstream(notifyDownstream)
                        .withDownstreamDepth(depth)
                        .withConfig(new Webhook())));
    return AlertFixtures.stored(
        SdkClients.adminClient().eventSubscriptions().create(request).getId());
  }
}
