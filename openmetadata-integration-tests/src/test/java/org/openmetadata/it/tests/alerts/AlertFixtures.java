package org.openmetadata.it.tests.alerts;

import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionCategory.EXTERNAL;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.EventConsumers;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.events.AlertFilteringInput;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.Argument;
import org.openmetadata.schema.entity.events.ArgumentsInput;
import org.openmetadata.schema.entity.events.Effect;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.AlertRows;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.EventSubscriptionDAOs.EventSubscriptionDAO;
import org.openmetadata.service.jdbi3.EventSubscriptionRepository;

/** Alerts for tests that drive their turns themselves. */
public final class AlertFixtures {

  private static final int ONE_DAY_SECONDS = 86400;

  private AlertFixtures() {}

  /**
   * A user who may create alerts and try notification templates, and may edit no alert it did not
   * create.
   */
  static OpenMetadataClient alertCreatorClient() {
    String name = "alertcreator" + UUID.randomUUID().toString().substring(0, 8);
    String email = name + "@open-metadata.org";
    OpenMetadataClient admin = SdkClients.adminClient();
    Rule create =
        new Rule()
            .withName(name + "Create")
            .withOperations(List.of(MetadataOperation.CREATE))
            .withResources(List.of(Entity.EVENT_SUBSCRIPTION, Entity.NOTIFICATION_TEMPLATE))
            .withEffect(Rule.Effect.ALLOW);
    Policy policy =
        admin
            .policies()
            .create(new CreatePolicy().withName(name + "Policy").withRules(List.of(create)));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(name + "Role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    admin
        .users()
        .create(new CreateUser().withName(name).withEmail(email).withRoles(List.of(role.getId())));
    return SdkClients.createClient(name, email, new String[] {});
  }

  public static SubscriptionDestination external(
      SubscriptionDestination.SubscriptionType type, String endpoint) {
    return new SubscriptionDestination()
        .withType(type)
        .withCategory(EXTERNAL)
        .withConfig(new Webhook().withEndpoint(URI.create(endpoint)));
  }

  public static EventSubscription tableAlert(
      TestNamespace ns,
      String name,
      String consumerClassName,
      List<SubscriptionDestination> destinations) {
    return created(ns, tableAlertRequest(ns, name, consumerClassName, destinations));
  }

  /**
   * A table alert that never runs, for a test of what is stored: an enabled one would send every
   * table change the rest of the suite makes to its destinations while it exists.
   */
  public static EventSubscription disabledTableAlert(
      TestNamespace ns, String name, List<SubscriptionDestination> destinations) {
    return created(ns, tableAlertRequest(ns, name, null, destinations).withEnabled(false));
  }

  /** A table alert that lets through only the events of {@code scopeFqn} and what it contains. */
  public static EventSubscription tableAlertScopedTo(
      TestNamespace ns,
      String name,
      String consumerClassName,
      List<SubscriptionDestination> destinations,
      String scopeFqn) {
    ArgumentsInput onlyTheScope =
        new ArgumentsInput()
            .withName("filterByFqn")
            .withEffect(Effect.INCLUDE)
            .withArguments(
                List.of(new Argument().withName("fqnList").withInput(List.of(scopeFqn))));
    return created(
        ns,
        tableAlertRequest(ns, name, consumerClassName, destinations)
            .withInput(new AlertFilteringInput().withFilters(List.of(onlyTheScope))));
  }

  private static CreateEventSubscription tableAlertRequest(
      TestNamespace ns,
      String name,
      String consumerClassName,
      List<SubscriptionDestination> destinations) {
    return new CreateEventSubscription()
        .withName(ns.prefix(name))
        .withAlertType(AlertType.NOTIFICATION)
        .withResources(List.of(Entity.TABLE))
        .withClassName(consumerClassName)
        .withEnabled(true)
        .withBatchSize(100)
        .withPollInterval(ONE_DAY_SECONDS)
        .withDestinations(destinations);
  }

  // Deleted when the test ends, so it stops reading the suite's changes.
  private static EventSubscription created(TestNamespace ns, CreateEventSubscription request) {
    UUID id = SdkClients.adminClient().eventSubscriptions().create(request).getId();
    ns.trackRoot(Entity.EVENT_SUBSCRIPTION, id);
    return stored(id);
  }

  // Never from a cache: a test thread keeps what it read before, as any thread does.
  public static EventSubscription stored(UUID alertId) {
    return AlertRows.readOrNull(alertId);
  }

  /** Writes the row as an upgrade or another product would, behind the server's back. */
  public static EventSubscription writeBehindTheServer(EventSubscription alert) {
    dao().update(alert);
    EntityRepository.invalidateCacheForEntity(
        Entity.EVENT_SUBSCRIPTION, alert.getId(), alert.getFullyQualifiedName());
    return stored(alert.getId());
  }

  /**
   * Whether the runtime holds a claim row for the alert: it has one while the alert exists, and a
   * turn still running for a deleted alert can no longer commit once it is gone. The row itself is
   * the subject, so it is read through the suite's own handle.
   */
  public static boolean claimExists(UUID alertId) {
    return TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle ->
                    handle
                        .createQuery("SELECT COUNT(*) FROM consumer_claim WHERE consumerKey = :key")
                        .bind("key", alertId.toString())
                        .mapTo(Integer.class)
                        .one())
        > 0;
  }

  public static String position(UUID alertId) {
    return dao().getSubscriberExtension(alertId.toString(), LedgerKeys.POSITION);
  }

  /** The enabled alert's position, as the operator endpoint shows it. */
  public static long offsetOf(UUID alertId) {
    return EventConsumers.position(alertId);
  }

  public static EventSubscriptionDAO dao() {
    return Entity.getCollectionDAO().eventSubscriptionDAO();
  }

  public static EventSubscriptionRepository repository() {
    return (EventSubscriptionRepository) Entity.getEntityRepository(Entity.EVENT_SUBSCRIPTION);
  }
}
