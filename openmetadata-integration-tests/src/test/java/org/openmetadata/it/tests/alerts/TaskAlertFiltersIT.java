package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.events.AlertFilteringInput;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.api.feed.CreateAnnouncement;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.Argument;
import org.openmetadata.schema.entity.events.ArgumentsInput;
import org.openmetadata.schema.entity.events.Effect;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;

/**
 * An alert on tasks or announcements can be scoped like an alert on assets, and the owner and FQN it
 * is scoped by are those of the asset the task or announcement is about.
 */
@ExtendWith(TestNamespaceExtension.class)
class TaskAlertFiltersIT {

  private static final int ONE_DAY_SECONDS = 86400;
  private static final long ONE_DAY_MILLIS = 86_400_000L;

  @Test
  void taskAlertFiresOnlyForWhatEveryFilterNames(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    User steward = user(ns, "steward");
    DatabaseSchema schema = schema(ns);
    Domain domain = domain(ns);
    Table scoped = table(schema, ns, steward, domain);
    Table ownedBySomeoneElse = table(schema, ns, user(ns, "other"), domain);
    Table outsideTheSchema = table(schema(ns), ns, steward, domain);
    Table outsideTheDomain = table(schema, ns, steward, domain(ns));
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert =
          alert(
              ns,
              Entity.TASK,
              receiver,
              filter("filterByOwnerName", "ownerNameList", steward.getName()),
              filter("filterByFqn", "fqnList", schema.getFullyQualifiedName()),
              filter("filterByDomain", "domainList", domain.getFullyQualifiedName()),
              filter("filterByUpdaterName", "updateByUserList", "admin"),
              filter("filterByEventType", "eventTypeList", EventType.ENTITY_CREATED.value()));

      admin.tasks().create(taskAbout(ownedBySomeoneElse));
      admin.tasks().create(taskAbout(outsideTheSchema));
      admin.tasks().create(taskAbout(outsideTheDomain));
      clientOf(steward).tasks().create(taskAbout(scoped));
      UUID first = admin.tasks().create(taskAbout(scoped)).getId();
      admin.tasks().addComment(first.toString(), "An update, which the alert leaves out");
      // Events are read in order, so the last one arriving proves the others were evaluated.
      UUID last = admin.tasks().create(taskAbout(scoped)).getId();

      assertDeliversExactly(alert, receiver, first, last);
    }
  }

  @Test
  void announcementAlertFiresOnlyForWhatEveryFilterNames(TestNamespace ns) throws Exception {
    User steward = user(ns, "steward");
    DatabaseSchema schema = schema(ns);
    Domain domain = domain(ns);
    Table scoped = table(schema, ns, steward, domain);
    Table ownedBySomeoneElse = table(schema, ns, user(ns, "other"), domain);
    Table outsideTheSchema = table(schema(ns), ns, steward, domain);
    Table outsideTheDomain = table(schema, ns, steward, domain(ns));
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert =
          alert(
              ns,
              Entity.ANNOUNCEMENT,
              receiver,
              filter("filterByOwnerName", "ownerNameList", steward.getName()),
              filter("filterByFqn", "fqnList", schema.getFullyQualifiedName()),
              filter("filterByDomain", "domainList", domain.getFullyQualifiedName()),
              filter("filterByUpdaterName", "updateByUserList", "admin"),
              filter("filterByEventType", "eventTypeList", EventType.ENTITY_CREATED.value()));

      announce(ns, ownedBySomeoneElse);
      announce(ns, outsideTheSchema);
      announce(ns, outsideTheDomain);
      UUID announced = announce(ns, scoped);

      assertDeliversExactly(alert, receiver, announced);
    }
  }

  @Test
  void approvalEventCarriesWhatIsBeingApproved(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Glossary glossary =
        admin
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("glossary"))
                    .withDescription("Terms under review")
                    .withReviewers(List.of(user(ns, "reviewer").getEntityReference())));
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert =
          alert(
              ns,
              Entity.TASK,
              receiver,
              filter("filterByFqn", "fqnList", glossary.getFullyQualifiedName()),
              filter("filterByEventType", "eventTypeList", EventType.ENTITY_CREATED.value()));

      admin
          .glossaryTerms()
          .create(
              new CreateGlossaryTerm()
                  .withName("churn")
                  .withDisplayName("Churn Rate")
                  .withDescription("Share of customers lost in a period")
                  .withGlossary(glossary.getFullyQualifiedName()));
      DirectTick.runUntil(
          alert, "to receive the approval task", () -> !receiver.received().isEmpty());

      JsonNode event = JsonUtils.readTree(receiver.received().getFirst().body());
      JsonNode task = JsonUtils.readTree(entityJson(event));
      assertEquals("Approval", task.at("/category").asText());
      assertEquals("Churn Rate", task.at("/about/displayName").asText());
      assertEquals("Share of customers lost in a period", task.at("/about/description").asText());
    }
  }

  private static String entityJson(JsonNode event) {
    JsonNode entity = event.get("entity");
    return entity.isTextual() ? entity.asText() : entity.toString();
  }

  private static void assertDeliversExactly(
      EventSubscription alert, RecordingReceiver receiver, UUID... expected) {
    List<String> ids = List.of(expected).stream().map(UUID::toString).toList();
    DirectTick.runUntil(
        alert, "to deliver " + ids.getLast(), () -> deliveredIds(receiver).contains(ids.getLast()));
    assertEquals(ids, deliveredIds(receiver));
  }

  private static List<String> deliveredIds(RecordingReceiver receiver) {
    return receiver.received().stream()
        .map(request -> JsonUtils.readTree(request.body()).get("entityId").asText())
        .toList();
  }

  private static EventSubscription alert(
      TestNamespace ns, String source, RecordingReceiver receiver, ArgumentsInput... filters) {
    CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix("scoped_" + source))
            .withAlertType(AlertType.NOTIFICATION)
            .withResources(List.of(source))
            .withInput(new AlertFilteringInput().withFilters(new ArrayList<>(List.of(filters))))
            .withEnabled(true)
            .withBatchSize(100)
            .withPollInterval(ONE_DAY_SECONDS)
            .withDestinations(List.of(AlertFixtures.external(WEBHOOK, receiver.url("/" + source))));
    UUID id = SdkClients.adminClient().eventSubscriptions().create(request).getId();
    ns.trackRoot(Entity.EVENT_SUBSCRIPTION, id);
    EventSubscription alert = AlertFixtures.stored(id);
    QuietAlert.awaitScheduledTickIsOver(alert);
    return alert;
  }

  private static ArgumentsInput filter(String name, String argument, String value) {
    return new ArgumentsInput()
        .withName(name)
        .withEffect(Effect.INCLUDE)
        .withArguments(
            new ArrayList<>(List.of(new Argument().withName(argument).withInput(List.of(value)))));
  }

  private static CreateTask taskAbout(Table table) {
    return new CreateTask()
        .withCategory(TaskCategory.Custom)
        .withType(TaskEntityType.CustomTask)
        .withDescription("Please check this table")
        .withAbout(linkTo(table));
  }

  private static UUID announce(TestNamespace ns, Table table) {
    long now = System.currentTimeMillis();
    return SdkClients.adminClient()
        .announcements()
        .create(
            new CreateAnnouncement()
                .withName(ns.prefix("announcement-" + ns.uniqueShortId()))
                .withDescription("This table moves next week")
                .withEntityLink(linkTo(table))
                .withStartTime(now)
                .withEndTime(now + ONE_DAY_MILLIS))
        .getId();
  }

  private static String linkTo(Table table) {
    return "<#E::table::%s>".formatted(table.getFullyQualifiedName());
  }

  private static User user(TestNamespace ns, String name) {
    String unique = name + ns.uniqueShortId();
    return SdkClients.adminClient()
        .users()
        .create(new CreateUser().withName(unique).withEmail(unique + "@test.om.org"));
  }

  private static DatabaseSchema schema(TestNamespace ns) {
    String id = ns.uniqueShortId();
    DatabaseService service = DatabaseServiceTestFactory.createPostgresWithName("sv" + id, ns);
    return DatabaseSchemaTestFactory.createSimpleWithName("sc" + id, ns, service);
  }

  private static OpenMetadataClient clientOf(User user) {
    return SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
  }

  private static Domain domain(TestNamespace ns) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix("domain" + ns.uniqueShortId()))
                .withDescription("Scopes an alert")
                .withDomainType(CreateDomain.DomainType.AGGREGATE));
  }

  private static Table table(DatabaseSchema schema, TestNamespace ns, User owner, Domain domain) {
    Table table =
        TableTestFactory.createSimpleWithName(
            "tb" + ns.uniqueShortId(), ns, schema.getFullyQualifiedName());
    table.setOwners(List.of(owner.getEntityReference()));
    table.setDomains(List.of(domain.getEntityReference()));
    return SdkClients.adminClient().tables().update(table.getId().toString(), table);
  }
}
