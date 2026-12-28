package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.Consumers;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.MigrationDAO;
import org.openmetadata.service.migration.utils.DataMigrationStep;
import org.openmetadata.service.migration.utils.v210.ConsumerIdMigration;

/**
 * The upgrade to the release where an alert names its consumer by id. An alert stored under its
 * consumer's class names that consumer's id afterwards; one naming a consumer nothing answers to
 * is left as it is. The step reads every alert row, so it runs on a scratch database holding the
 * rows of this test's alerts, as a previous release stored them.
 */
@ExtendWith(TestNamespaceExtension.class)
class ConsumerIdMigrationIT {
  private static final String STORED_BEFORE_IDS =
      "org.openmetadata.service.apps.bundles.changeEvent.AlertPublisher";
  private static final String NOTHING_ANSWERS = "org.example.NoSuchConsumer";
  private static final String ALERTS = "event_subscription_entity";
  private static final List<SubscriptionDestination> UNUSED =
      List.of(AlertFixtures.external(WEBHOOK, "http://localhost:9/unused"));

  @Test
  void anAlertStoredUnderItsConsumersClassNamesItsId(TestNamespace ns) {
    EventSubscription byClass = AlertFixtures.tableAlert(ns, "by_class", null, UNUSED);
    EventSubscription byNobody = AlertFixtures.tableAlert(ns, "by_nobody", null, UNUSED);

    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, ALERTS);
          storeNaming(handle, byClass.withClassName(STORED_BEFORE_IDS));
          storeNaming(handle, byNobody.withClassName(NOTHING_ANSWERS));

          ConsumerIdMigration.storeConsumerIds(handle.attach(CollectionDAO.class));

          assertEquals(Consumers.DEFAULT, className(handle, byClass));
          assertEquals(NOTHING_ANSWERS, className(handle, byNobody));
        });
  }

  /**
   * The suite's bootstrap ran the real migration workflow, so the step already recorded its marker,
   * and a later re-run of 2.1.0 does not run it again.
   */
  @Test
  void theUpgradeRecordedTheStepSoAReRunLeavesTheAlertsAlone() {
    MigrationDAO migrationDAO = TestSuiteBootstrap.getJdbi().onDemand(MigrationDAO.class);
    AtomicInteger runs = new AtomicInteger();

    DataMigrationStep.runOnce(
        migrationDAO, "2.1.0", ConsumerIdMigration.STEP_NAME, runs::incrementAndGet);

    assertEquals(0, runs.get(), "the upgrade already stored the ids, a re-run must not");
  }

  // The server's row for the alert, copied in and naming its consumer as a previous release did.
  private static void storeNaming(Handle handle, EventSubscription alert) {
    ScratchTables.copyRows(handle, ALERTS, "id", List.of(alert.getId().toString()));
    handle
        .attach(CollectionDAO.class)
        .eventSubscriptionDAO()
        .update(alert.getId(), alert.getFullyQualifiedName(), JsonUtils.pojoToJson(alert));
  }

  private static String className(Handle handle, EventSubscription alert) {
    String json =
        handle
            .attach(CollectionDAO.class)
            .eventSubscriptionDAO()
            .findById(ALERTS, alert.getId(), "");
    return JsonUtils.readValue(json, EventSubscription.class).getClassName();
  }
}
