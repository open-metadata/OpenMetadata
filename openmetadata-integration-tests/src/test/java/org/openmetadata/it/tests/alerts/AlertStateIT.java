package org.openmetadata.it.tests.alerts;

import org.openmetadata.it.util.SharedResourceLocks;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionCategory.EXTERNAL;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.alerts.AlertScope;
import org.openmetadata.it.alerts.AlertTrail;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.EventConsumers;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.events.AlertHealth;
import org.openmetadata.schema.entity.events.AlertMetrics;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.DestinationHealth;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.EventSubscriptionOffset;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.events.SubscriptionStatus;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.events.EventSubscriptionService;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.AlertDiagnostics;
import org.openmetadata.service.alerting.AlertDispatch;
import org.openmetadata.service.alerting.AlertingLifecycle;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.events.consumer.AlertRows;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;
import org.openmetadata.service.jdbi3.EventSubscriptionDAOs.EventSubscriptionDAO;
import org.openmetadata.service.jdbi3.EventSubscriptionDAOs.EventSubscriptionDAO.FailedEventRow;
import org.openmetadata.service.jdbi3.EventSubscriptionRepository;
import org.openmetadata.service.resources.events.subscription.EventSubscriptionMapper;

/**
 * The stored alert is the authority, the runtime lists it from every write path, and what its turns
 * leave behind lives in rows that edits and restarts never reset.
 *
 * <p>Isolated: two tests run the alert reconciler, which reads and removes the rows of every alert
 * on the server, not only the test's own.
 */
@ExtendWith(TestNamespaceExtension.class)
@ResourceLock(value = SharedResourceLocks.ALERT_RECONCILER, mode = ResourceAccessMode.READ_WRITE)
class AlertStateIT {

  private static final int ONE_DAY_SECONDS = 86400;
  // Both tables derive a NOT NULL timestamp column from the document.
  private static final String WITH_TIMESTAMP = "{\"timestamp\":1}";
  private static final String ALERTS_PATH = "/v1/events/subscriptions";
  private static final String ENABLE_PATCH =
      "[{\"op\":\"replace\",\"path\":\"/enabled\",\"value\":true}]";

  @Test
  void everyWritePathKeepsTheRuntimeInStep(TestNamespace ns) throws Exception {
    EventSubscriptionService rest = SdkClients.adminClient().eventSubscriptions();
    CreateEventSubscription request = request(ns, "in_step_rest", true);
    EventSubscription created = rest.create(request);
    assertNotNull(position(created), "REST create writes the position row with the alert");
    EventConsumers.awaitListed(created.getId());

    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, ALERTS_PATH, request.withEnabled(false), EventSubscription.class);
    EventConsumers.awaitNotListed(created.getId());

    rest.patch(created.getId(), JsonUtils.readTree(ENABLE_PATCH));
    EventConsumers.awaitListed(created.getId());

    rest.delete(created.getId().toString(), Map.of("hardDelete", "true"));
    awaitClaimAndRowsGone(created);
  }

  @Test
  void repositoryWritePathsKeepTheRuntimeInStep(TestNamespace ns) throws Exception {
    EventSubscription created = create(ns, "in_step_repository", true);
    EventConsumers.awaitListed(created.getId());

    EventSubscription disabled =
        repository().createOrUpdate(null, created.withEnabled(false), "admin").getEntity();
    EventConsumers.awaitNotListed(disabled.getId());

    repository().createOrUpdate(null, disabled.withEnabled(true), "admin");
    EventConsumers.awaitListed(created.getId());

    repository().deleteInternal("admin", created.getId(), true, true);
    awaitClaimAndRowsGone(created);
  }

  @Test
  void bulkCreateListsEveryAlert(TestNamespace ns) throws Exception {
    EventSubscriptionMapper mapper = new EventSubscriptionMapper();
    List<EventSubscription> alerts =
        List.of(
            mapper.createToEntity(request(ns, "bulk_one", true), "admin"),
            mapper.createToEntity(request(ns, "bulk_two", true), "admin"));

    repository().createMany(null, alerts);

    assertNotNull(position(alerts.getFirst()), "the first alert's position row");
    assertNotNull(position(alerts.getLast()), "the second alert's position row");
    EventConsumers.awaitListed(alerts.getFirst().getId());
    EventConsumers.awaitListed(alerts.getLast().getId());
  }

  // A not-found marker can outlive a delete that rolled back; the stored alert still answers.
  @Test
  void aNotFoundMarkerCannotHideALiveAlert(TestNamespace ns) {
    assumeTrue(TestSuiteBootstrap.isRedisEnabled(), "the not-found cache needs Redis");
    EventSubscription alert = create(ns, "marked_gone", false);
    markNotFound(alert);
    try {
      assertNotNull(AlertRows.readOrNull(alert.getId()));
    } finally {
      unmarkNotFound(alert);
    }
  }

  // A turn reads its alert when it opens and again before it ends, on one thread.
  @Test
  void rowReadTwiceOnOneThreadSeesWhatChangedInBetween(TestNamespace ns) {
    EventSubscription alert = create(ns, "read_twice", false);
    assertNotNull(AlertRows.readOrNull(alert.getId()));

    dao().update(alert.withDescription("changed by another server"));

    assertEquals("changed by another server", AlertRows.readOrNull(alert.getId()).getDescription());
  }

  // Only the alert's own row says whether it is gone. A row it refers to can be missing, after a
  // direct delete or an old upgrade, or soft deleted; the alert keeps its rows and sends. It is
  // paused while its rows are rewritten, so no turn of the server's commits over the backdated
  // position before the reconciler reads it, and resumed to send.
  @Test
  void anAlertWhoseRelatedRowsAreGoneStillRuns(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert =
          AlertFixtures.tableAlertScopedTo(
              ns,
              "related_rows_gone",
              null,
              List.of(AlertFixtures.external(WEBHOOK, receiver.url("/webhook"))),
              scope.fqn());
      QuietAlert.pause(alert);
      User owner = UserTestFactory.createUser(ns, "soft_deleted_owner");
      relateTo(alert, owner.getId(), Entity.USER, Relationship.OWNS);
      SdkClients.adminClient().users().delete(owner.getId());
      relateTo(alert, UUID.randomUUID(), Entity.USER, Relationship.OWNS);
      relateTo(alert, UUID.randomUUID(), Entity.DOMAIN, Relationship.HAS);
      Entity.getCollectionDAO()
          .relationshipDAO()
          .insert(
              alert.getId(),
              UUID.randomUUID(),
              Entity.EVENT_SUBSCRIPTION,
              Entity.NOTIFICATION_TEMPLATE,
              Relationship.USES.ordinal());
      backdatePosition(alert);

      assertNotNull(AlertRows.readOrNull(alert.getId()));
      AlertingLifecycle.getInstance().reconcileNow();
      EventConsumers.awaitListed(alert.getId());
      assertNotNull(position(alert), "and its rows are kept");

      EventConsumers.resume(alert.getId().toString());
      Table table = scope.table(ns, "related_rows_gone");
      AlertTrail.awaitOnRecord(alert.getId(), table.getId());
      assertEquals(
          1L, sendsAbout(receiver, table), "the table's event is sent with the system template");
    }
  }

  private static long sendsAbout(RecordingReceiver receiver, Table table) {
    return receiver.received().stream()
        .filter(send -> send.body().contains(table.getId().toString()))
        .count();
  }

  @Test
  void healthSurvivesEditAndRestart(TestNamespace ns) throws Exception {
    EventSubscription alert = create(ns, "health_survives", true);
    SubscriptionDestination destination = alert.getDestinations().getFirst();
    reportFailed(alert, destination);

    save(alert.withDescription("edited"));

    assertEquals(SubscriptionStatus.Status.FAILED, statusOf(alert, destination));
  }

  // Disabled is read from the destination as it is now, and what its turns reported stays behind
  // it.
  @Test
  void disabledDestinationReadsDisabledWhateverItsHistory(TestNamespace ns) throws Exception {
    EventSubscription alert = create(ns, "disabled_reads_disabled", true);
    SubscriptionDestination destination = alert.getDestinations().getFirst();
    reportFailed(alert, destination);

    save(withDestinationEnabled(alert, false));

    assertEquals(SubscriptionStatus.Status.DISABLED, statusOf(alert, destination));
    assertEquals(
        SubscriptionStatus.Status.DISABLED,
        shownStatusOf(AlertDiagnostics.destinationsWithStatus(AlertRows.read(alert.getId()))));
    assertEquals(
        SubscriptionStatus.Status.DISABLED,
        shownStatusOf(AlertDiagnostics.listDestinations(alert.getId())));

    save(withDestinationEnabled(AlertRows.read(alert.getId()), true));

    assertEquals(SubscriptionStatus.Status.FAILED, statusOf(alert, destination));
  }

  @Test
  void destinationDisabledAtFirstScheduleReadsActiveOnceEnabled(TestNamespace ns) throws Exception {
    CreateEventSubscription request = request(ns, "disabled_at_first", true);
    request.getDestinations().getFirst().setEnabled(false);
    EventSubscription alert =
        AlertRows.read(SdkClients.adminClient().eventSubscriptions().create(request).getId());
    SubscriptionDestination destination = alert.getDestinations().getFirst();

    assertEquals(SubscriptionStatus.Status.DISABLED, statusOf(alert, destination));
    assertTrue(
        JsonUtils.readValue(health(alert), AlertHealth.class).getDestinations().isEmpty(),
        "only what turns report is stored");

    save(withDestinationEnabled(alert, true));

    assertEquals(SubscriptionStatus.Status.ACTIVE, statusOf(alert, destination));
  }

  @Test
  void saveThatRollsBackWritesNothing(TestNamespace ns) throws Exception {
    EventSubscription alert =
        new EventSubscriptionMapper().createToEntity(request(ns, "outer_rollback", true), "admin");

    assertThrows(
        IllegalStateException.class,
        () ->
            repository()
                .executeInTransaction(
                    () -> {
                      repository().create(null, alert);
                      throw new IllegalStateException("the outer work failed");
                    }));

    assertNull(position(alert), "no row of the alert is written");
    assertFalse(AlertFixtures.claimExists(alert.getId()));
    assertNull(AlertRows.readOrNull(alert.getId()));
  }

  @Test
  void deleteThatRollsBackKeepsTheAlertAndRows(TestNamespace ns) throws Exception {
    EventSubscription alert = create(ns, "delete_rollback", true);

    assertThrows(
        IllegalStateException.class,
        () ->
            repository()
                .executeInTransaction(
                    () -> {
                      repository().delete("admin", alert.getId(), false, true);
                      throw new IllegalStateException("the outer work failed");
                    }));

    assertNotNull(AlertRows.readOrNull(alert.getId()));
    assertNotNull(position(alert));
    EventConsumers.awaitListed(alert.getId());
  }

  // An alert another entity contains is deleted with it, through the cascade.
  @Test
  void cascadeDeleteRemovesTheClaimAndRows(TestNamespace ns) throws Exception {
    for (boolean hardDelete : List.of(true, false)) {
      EventSubscription alert = create(ns, "cascade_" + hardDelete, true);
      Glossary parent =
          SdkClients.adminClient()
              .glossaries()
              .create(
                  new CreateGlossary()
                      .withName(ns.shortPrefix("owner_" + hardDelete))
                      .withDescription("contains an alert"));
      Entity.getCollectionDAO()
          .relationshipDAO()
          .insert(
              parent.getId(),
              alert.getId(),
              Entity.GLOSSARY,
              Entity.EVENT_SUBSCRIPTION,
              Relationship.CONTAINS.ordinal());

      Entity.getEntityRepository(Entity.GLOSSARY).delete("admin", parent.getId(), true, hardDelete);

      assertNull(AlertRows.readOrNull(alert.getId()));
      awaitClaimAndRowsGone(alert);
    }
  }

  // A test send is a question about an endpoint, not something that happened to the alert.
  @Test
  void testSendLeavesLiveHealthUnchanged(TestNamespace ns) throws Exception {
    EventSubscription alert = create(ns, "test_send_health", true);
    // Sent as a client reads it: the stored copy holds encrypted secrets a caller may not send.
    SubscriptionDestination destination =
        SdkClients.adminClient()
            .eventSubscriptions()
            .get(alert.getId().toString())
            .getDestinations()
            .getFirst();
    String before = health(alert);
    String storedBefore =
        JsonUtils.pojoToJson(AlertFixtures.stored(alert.getId()).getDestinations());

    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            ALERTS_PATH + "/testDestination",
            Map.of("destinations", List.of(destination)),
            Object.class);

    assertEquals(before, health(alert));
    assertEquals(
        storedBefore, JsonUtils.pojoToJson(AlertFixtures.stored(alert.getId()).getDestinations()));
  }

  @Test
  void diagnosticsReadCreatesNoRow(TestNamespace ns) {
    EventSubscription neverScheduled = create(ns, "never_scheduled", false);

    EventSubscriptionOffset reported =
        AlertingLifecycle.getInstance()
            .getEventSubscriptionOffset(neverScheduled.getId())
            .orElseThrow();

    assertEquals(reported.getStartingOffset(), reported.getCurrentOffset());
    assertNull(position(neverScheduled), "a read must not decide where an alert starts");
  }

  @Test
  void firstReconcileRemovesRowsOfAlertsDeletedBeforeTheUpgrade() throws Exception {
    String gone = UUID.randomUUID().toString();
    EventSubscriptionOffset longAgo =
        new EventSubscriptionOffset()
            .withCurrentOffset(1L)
            .withStartingOffset(1L)
            .withTimestamp(System.currentTimeMillis() - 3_600_000L);
    dao()
        .upsertSubscriberExtension(
            gone, LedgerKeys.POSITION, "eventSubscriptionOffset", JsonUtils.pojoToJson(longAgo));
    AlertMetrics counted =
        new AlertMetrics()
            .withTotalEvents(1)
            .withSuccessEvents(1)
            .withFailedEvents(0)
            .withTimestamp(longAgo.getTimestamp());
    dao()
        .upsertSubscriberExtension(
            gone, LedgerKeys.COUNTERS, "alertMetrics", JsonUtils.pojoToJson(counted));
    dao()
        .batchUpsertSuccessfulChangeEvents(
            List.of(UUID.randomUUID().toString()),
            List.of(gone),
            List.of(WITH_TIMESTAMP),
            List.of(1L));
    dao()
        .batchUpsertFailedEvents(
            gone,
            List.of(
                new FailedEventRow(
                    AlertDispatch.FAILED_EVENT_EXTENSION + "-" + UUID.randomUUID(),
                    WITH_TIMESTAMP,
                    "test")));

    AlertingLifecycle.getInstance().reconcileNow();

    assertTrue(dao().listSubscriberExtensions(gone).isEmpty(), "position and counters");
    assertEquals(0, dao().getSuccessfulRecordCount(gone), "delivered rows");
    assertEquals(0, dao().countFailedEventsById(gone), "failure rows");
  }

  private static EventSubscription create(TestNamespace ns, String name, boolean enabled) {
    UUID id =
        SdkClients.adminClient().eventSubscriptions().create(request(ns, name, enabled)).getId();
    return Entity.getEntity(Entity.EVENT_SUBSCRIPTION, id, "*", Include.NON_DELETED);
  }

  private static CreateEventSubscription request(TestNamespace ns, String name, boolean enabled) {
    SubscriptionDestination destination =
        new SubscriptionDestination()
            .withType(WEBHOOK)
            .withCategory(EXTERNAL)
            .withConfig(new Webhook().withEndpoint(URI.create("http://localhost:9/unused")));
    return new CreateEventSubscription()
        .withName(ns.prefix(name))
        .withAlertType(AlertType.NOTIFICATION)
        .withResources(List.of(Entity.TABLE))
        .withEnabled(enabled)
        .withPollInterval(ONE_DAY_SECONDS)
        .withDestinations(List.of(destination));
  }

  // A turn that was running when the delete landed finishes first.
  private static void awaitClaimAndRowsGone(EventSubscription alert) {
    Awaitility.await("the claim row of the deleted alert to be gone")
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertFalse(AlertFixtures.claimExists(alert.getId())));
    assertNull(position(alert), "and every row of the alert");
  }

  private static String position(EventSubscription alert) {
    return dao().getSubscriberExtension(alert.getId().toString(), LedgerKeys.POSITION);
  }

  // Past the reconciler's minimum age, so rows it thought orphaned would be removed.
  private static void backdatePosition(EventSubscription alert) {
    EventSubscriptionOffset backdated =
        JsonUtils.readValue(position(alert), EventSubscriptionOffset.class)
            .withTimestamp(System.currentTimeMillis() - 3_600_000L);
    dao()
        .upsertSubscriberExtension(
            alert.getId().toString(),
            LedgerKeys.POSITION,
            "eventSubscriptionOffset",
            JsonUtils.pojoToJson(backdated));
  }

  private static void relateTo(
      EventSubscription alert, UUID fromId, String fromType, Relationship relationship) {
    Entity.getCollectionDAO()
        .relationshipDAO()
        .insert(fromId, alert.getId(), fromType, Entity.EVENT_SUBSCRIPTION, relationship.ordinal());
  }

  private static void markNotFound(EventSubscription alert) {
    CacheBundle.getNotFoundCache().markNotFoundById(Entity.EVENT_SUBSCRIPTION, alert.getId());
  }

  private static void unmarkNotFound(EventSubscription alert) {
    CacheBundle.getNotFoundCache()
        .invalidate(Entity.EVENT_SUBSCRIPTION, alert.getId(), alert.getFullyQualifiedName());
  }

  private static void reportFailed(EventSubscription alert, SubscriptionDestination destination) {
    AlertHealth failing = JsonUtils.readValue(health(alert), AlertHealth.class);
    failing
        .getDestinations()
        .put(
            destination.getId().toString(),
            new DestinationHealth()
                .withConsecutiveFailedTicks(1)
                .withStatus(
                    new SubscriptionStatus()
                        .withStatus(SubscriptionStatus.Status.FAILED)
                        .withLastFailedReason("connection refused")
                        .withTimestamp(System.currentTimeMillis())));
    dao()
        .upsertSubscriberExtension(
            alert.getId().toString(),
            LedgerKeys.HEALTH,
            "alertHealth",
            JsonUtils.pojoToJson(failing));
  }

  private static EventSubscription withDestinationEnabled(
      EventSubscription alert, boolean enabled) {
    alert.getDestinations().getFirst().setEnabled(enabled);
    return alert;
  }

  private static void save(EventSubscription alert) {
    repository().createOrUpdate(null, alert, "admin");
  }

  private static SubscriptionStatus.Status statusOf(
      EventSubscription alert, SubscriptionDestination destination) {
    return AlertDiagnostics.destinationStatus(alert.getId(), destination.getId()).getStatus();
  }

  private static SubscriptionStatus.Status shownStatusOf(
      List<SubscriptionDestination> destinations) {
    return ((SubscriptionStatus) destinations.getFirst().getStatusDetails()).getStatus();
  }

  private static String health(EventSubscription alert) {
    return dao().getSubscriberExtension(alert.getId().toString(), LedgerKeys.HEALTH);
  }

  private static EventSubscriptionDAO dao() {
    return Entity.getCollectionDAO().eventSubscriptionDAO();
  }

  private static EventSubscriptionRepository repository() {
    return (EventSubscriptionRepository) Entity.getEntityRepository(Entity.EVENT_SUBSCRIPTION);
  }
}
