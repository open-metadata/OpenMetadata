package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.alerts.AlertTrail;
import org.openmetadata.it.util.EventConsumers;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * An alert records the glossary term values its events carry, and each reader of its listings is
 * shown the values it may view.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class GlossaryAlertListingIT {

  private static final String BASE = "/v1/events/subscriptions";

  @Test
  void everyAlertListingShowsAReaderOnlyTheTermValuesItMayView(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    User viewer = readerHidingUnownedTeams(admin, ns);
    OpenMetadataClient reader =
        SdkClients.createClient(viewer.getEmail(), viewer.getEmail(), new String[] {});
    String hidden = team(admin, ns, "alert_hidden", null).getId().toString();
    String shown = team(admin, ns, "alert_shown", viewer.getEntityReference()).getId().toString();
    Glossary glossary = glossary(admin, ns);
    GlossaryTerm term =
        admin
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("Alerted")
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("Term the alerts record"));

    try (RecordingReceiver receiver = new RecordingReceiver()) {
      receiver.answer("/failing", 500);
      EventSubscription delivered = termAlert(admin, ns, "term_delivered", receiver, "/webhook");
      EventSubscription failed = termAlert(admin, ns, "term_failed", receiver, "/failing");
      QuietAlert.pause(delivered);
      EventSubscription unread = termAlert(admin, ns, "term_unread", receiver, "/webhook");
      QuietAlert.pause(failed);
      QuietAlert.pause(unread);
      admin
          .glossaryTerms()
          .patch(
              term.getId().toString(),
              JsonUtils.readTree(
                  "[{\"op\":\"add\",\"path\":\"/propertyValues/steward\",\"value\":[\""
                      + hidden
                      + "\",\""
                      + shown
                      + "\"]}]"));
      runUntilOnRecord(delivered, term);
      runUntilOnRecord(failed, term);

      List<String> paths = new ArrayList<>(deliveriesOf(delivered));
      paths.addAll(failuresOf(failed));
      paths.addAll(diagnosticsOf(unread));
      for (String path : paths) {
        String adminSees = get(admin, path);
        String readerSees = get(reader, path);
        assertTrue(adminSees.contains(hidden), path + " hid a value from the admin");
        assertTrue(adminSees.contains(shown), path + " hid a value from the admin");
        assertFalse(readerSees.contains(hidden), path + " showed the reader " + readerSees);
        assertTrue(readerSees.contains(shown), path + " hid a viewable value: " + readerSees);
      }
    }
  }

  // The server's runtime sends the term's event once the alert is resumed; the unread alert stays
  // paused, so its event stays unread.
  private static void runUntilOnRecord(EventSubscription alert, GlossaryTerm term) {
    EventConsumers.resume(alert.getId().toString());
    AlertTrail.awaitOnRecord(alert.getId(), term.getId());
  }

  private static List<String> deliveriesOf(EventSubscription alert) {
    String byId = BASE + "/id/" + alert.getId();
    String byName = BASE + "/name/" + alert.getFullyQualifiedName();
    return List.of(
        byId + "/listEvents",
        byId + "/listSuccessfullySentChangeEvents",
        byName + "/listSuccessfullySentChangeEvents");
  }

  private static List<String> failuresOf(EventSubscription alert) {
    String byId = BASE + "/id/" + alert.getId();
    String byName = BASE + "/name/" + alert.getFullyQualifiedName();
    return List.of(
        byId + "/listEvents",
        byId + "/failedEvents",
        byName + "/failedEvents",
        BASE + "/listAllFailedEvents");
  }

  private static List<String> diagnosticsOf(EventSubscription alert) {
    return List.of(
        BASE + "/id/" + alert.getId() + "/diagnosticInfo",
        BASE + "/name/" + alert.getFullyQualifiedName() + "/diagnosticInfo");
  }

  private static String get(OpenMetadataClient client, String path) {
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET, path, null, RequestOptions.builder().queryParam("limit", "50").build());
  }

  private static EventSubscription termAlert(
      OpenMetadataClient admin,
      TestNamespace ns,
      String name,
      RecordingReceiver receiver,
      String path) {
    CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix(name))
            .withAlertType(AlertType.NOTIFICATION)
            .withResources(List.of(Entity.GLOSSARY_TERM))
            .withEnabled(true)
            .withBatchSize(100)
            .withPollInterval(86400)
            .withDestinations(List.of(AlertFixtures.external(WEBHOOK, receiver.url(path))));
    return AlertFixtures.stored(admin.eventSubscriptions().create(request).getId());
  }

  private static Glossary glossary(OpenMetadataClient admin, TestNamespace ns) {
    GlossaryTermProperty steward =
        new GlossaryTermProperty()
            .withName("steward")
            .withDatatype(GlossaryTermPropertyDatatype.ENTITY_REFERENCE)
            .withEntityTypes(new LinkedHashSet<>(Set.of(Entity.TEAM)))
            .withMultiValued(true);
    return ns.trackRoot(
        Entity.GLOSSARY,
        admin
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("alerted"))
                    .withDescription("Glossary the alerts record")
                    .withPropertyDefinitions(List.of(steward))));
  }

  private static Team team(
      OpenMetadataClient admin, TestNamespace ns, String name, EntityReference owner) {
    CreateTeam request =
        new CreateTeam().withName(ns.shortPrefix(name)).withTeamType(CreateTeam.TeamType.GROUP);
    if (owner != null) {
      request.withOwners(List.of(owner));
    }
    return ns.trackRoot(Entity.TEAM, admin.teams().create(request));
  }

  // The default organization policy lets every user view alerts and terms; this one hides the
  // teams the user does not own.
  private static User readerHidingUnownedTeams(OpenMetadataClient admin, TestNamespace ns) {
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.shortPrefix("p_hide"))
                    .withDescription("Hides the teams the user does not own")
                    .withRules(
                        List.of(
                            new Rule()
                                .withName("hideUnownedTeams")
                                .withResources(List.of(Entity.TEAM))
                                .withOperations(List.of(MetadataOperation.VIEW_ALL))
                                .withEffect(Rule.Effect.DENY)
                                .withCondition("!isOwner()"))));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.shortPrefix("r_hide"))
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String name = ns.shortPrefix("hider");
    return ns.trackRoot(
        Entity.USER,
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.openmetadata.org")
                    .withRoles(List.of(role.getId()))));
  }
}
