package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionCategory.EXTERNAL;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.EMAIL;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.ledger.AlertRecord;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.MigrationDAO;
import org.openmetadata.service.migration.utils.DataMigrationStep;
import org.openmetadata.service.migration.utils.v210.AlertBacklogMigration;

/**
 * The upgrade to the release where one destination costs only itself. An alert the previous
 * release stopped sending, because it could not build one of its destinations, sends again from
 * the upgrade on, not from the changes retained since it stopped.
 *
 * <p>The step reads every alert row, so it reads them from a scratch database holding only this
 * test's alerts, with the destinations the previous release stored. It records the skip through the
 * server's own alert ledger, for those alerts alone. Serial: it asserts that a skipped alert starts
 * at exactly the latest offset of the server's change event stream, which any concurrent change
 * moves.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class AlertBacklogMigrationIT {
  private static final String ALERTS = "event_subscription_entity";

  @Test
  void anAlertThePreviousReleaseCouldNotSendStartsFromTheUpgrade(TestNamespace ns) {
    EventSubscription unknownField =
        storedWith(
            ns,
            "unknown_field",
            destination(
                EMAIL, Map.of("receivers", List.of("a@example.com"), "httpMethod", "POST")));
    EventSubscription refusedEndpoint =
        storedWith(ns, "refused_endpoint", destination(WEBHOOK, Map.of("endpoint", "ftp://x.io")));
    EventSubscription healthy =
        storedWith(
            ns, "healthy", destination(WEBHOOK, Map.of("endpoint", "http://localhost:9/unused")));
    EventSubscription disabled = createdDisabled(ns);
    FixtureEvents.insert(FixtureEvents.tableEvents());
    long latest = Entity.getCollectionDAO().changeEventDAO().getLatestOffset();

    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, ALERTS);
          List.of(unknownField, refusedEndpoint, healthy, disabled)
              .forEach(alert -> storeAsThePreviousReleaseDid(handle, alert));
          AlertBacklogMigration.skipBacklogOfAlertsThePreviousReleaseCouldNotSend(
              handle.attach(CollectionDAO.class));
        });

    assertEquals(latest, AlertFixtures.offsetOf(unknownField.getId()));
    assertEquals(latest, AlertFixtures.offsetOf(refusedEndpoint.getId()));
    assertTrue(AlertFixtures.offsetOf(healthy.getId()) < latest, "a healthy alert keeps its place");
    assertFalse(AlertRecord.hasRows(disabled.getId()), "a disabled alert is left as it is");
  }

  /**
   * The suite's bootstrap ran the real migration workflow, so the skip already recorded its marker.
   * A later re-run of 2.1.0, which any change to a v210 helper triggers, must not skip again what
   * those alerts have not sent yet.
   */
  @Test
  void upgradeRecordedTheSkipSoAReRunKeepsWhatIsStillToSend() {
    MigrationDAO migrationDAO = TestSuiteBootstrap.getJdbi().onDemand(MigrationDAO.class);
    AtomicInteger runs = new AtomicInteger();

    DataMigrationStep.runOnce(
        migrationDAO, "2.1.0", AlertBacklogMigration.STEP_NAME, runs::incrementAndGet);

    assertEquals(0, runs.get(), "the upgrade already skipped the backlog, a re-run must not");
  }

  private static EventSubscription storedWith(
      TestNamespace ns, String name, SubscriptionDestination destination) {
    EventSubscription alert =
        AlertFixtures.tableAlert(
            ns, name, null, List.of(AlertFixtures.external(WEBHOOK, "http://localhost:9/unused")));
    QuietAlert.settle(alert);
    return alert.withDestinations(List.of(destination));
  }

  private static EventSubscription createdDisabled(TestNamespace ns) {
    CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix("disabled"))
            .withAlertType(AlertType.NOTIFICATION)
            .withResources(List.of(Entity.TABLE))
            .withEnabled(false)
            .withPollInterval(86400)
            .withDestinations(
                List.of(AlertFixtures.external(WEBHOOK, "http://localhost:9/unused")));
    EventSubscription alert =
        AlertFixtures.stored(SdkClients.adminClient().eventSubscriptions().create(request).getId());
    return alert.withDestinations(
        List.of(destination(WEBHOOK, Map.of("endpoint", "ftp://disabled.io"))));
  }

  // The server's row for the alert, copied in with the destinations the previous release stored.
  private static void storeAsThePreviousReleaseDid(Handle handle, EventSubscription alert) {
    ScratchTables.copyRows(handle, ALERTS, "id", List.of(alert.getId().toString()));
    handle
        .attach(CollectionDAO.class)
        .eventSubscriptionDAO()
        .update(alert.getId(), alert.getFullyQualifiedName(), JsonUtils.pojoToJson(alert));
  }

  private static SubscriptionDestination destination(
      SubscriptionDestination.SubscriptionType type, Map<String, Object> config) {
    return new SubscriptionDestination()
        .withId(UUID.randomUUID())
        .withType(type)
        .withCategory(EXTERNAL)
        .withEnabled(true)
        .withConfig(config);
  }
}
