package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.ApiAssertions.assertBadRequest;
import static org.openmetadata.it.util.ApiAssertions.assertNotFound;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * Alert event listings answer a bounded number of rows, and never the entity each event holds.
 * Each alert matches only the table of the test's own event.
 *
 * <p>Its alerts send while it runs, and the webhook secrets migration encrypts their endpoints
 * again, so the class holds {@link SharedResourceLocks#WEBHOOK_SECRETS_MIGRATION} for reading.
 */
@ResourceLock(value = SharedResourceLocks.WEBHOOK_SECRETS_MIGRATION, mode = ResourceAccessMode.READ)
@ExtendWith(TestNamespaceExtension.class)
class AlertListingLimitsIT {

  private static final String BASE = "/v1/events/subscriptions";
  private static final String OVER_THE_LIMIT = "1001";

  @Test
  void everyListingRefusesMoreRowsThanTheLimit(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert = webhookAlert(ns, "listing_limit", receiver);

      for (String path : listingsOf(alert)) {
        assertBadRequest(() -> get(path, OVER_THE_LIMIT), path + " accepted limit=1001");
      }
    }
  }

  @Test
  void listedEventsCarryWhatTheAlertPageShowsButNotTheEntity(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      receiver.answer("/failing", 500);
      EventSubscription delivered = webhookAlert(ns, "listing_delivered", receiver);
      EventSubscription failed = webhookAlert(ns, "listing_failed", receiver, "/failing");
      QuietAlert.awaitScheduledTickIsOver(delivered);
      QuietAlert.awaitScheduledTickIsOver(failed);

      long inserted = FixtureEvents.insert(List.of(ownEvent(ns)));
      DirectTick.runUntilPast(delivered, inserted);
      DirectTick.runUntilPast(failed, inserted);

      assertChangeEventsHaveNoEntity(
          rows(BASE + "/id/" + delivered.getId() + "/listSuccessfullySentChangeEvents"));
      assertChangeEventsHaveNoEntity(failedChangeEvents(failed));
      assertChangeEventsHaveNoEntity(typedEventData(delivered));
      assertChangeEventsHaveNoEntity(typedEventData(failed));
    }
  }

  @Test
  void unreadEventsInDiagnosticsAreMatchedButListedWithoutTheEntity(TestNamespace ns)
      throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert = webhookAlert(ns, "listing_unread", receiver);
      QuietAlert.awaitScheduledTickIsOver(alert);
      // Unread events are listed newest first, a page at a time, from where the alert stands.
      DirectTick.catchUp(alert);

      String event = ownEvent(ns);
      FixtureEvents.insert(List.of(event));

      String id = FixtureEvents.idOf(event);
      for (String path : diagnosticsOf(alert)) {
        JsonNode answer = pageHolding(path, id);
        assertChangeEventsHaveNoEntity(withId(answer.get("totalUnprocessedEventsList"), id));
        assertChangeEventsHaveNoEntity(withId(answer.get("relevantUnprocessedEventsList"), id));
      }
    }
  }

  // A typed refusal, such as a 429 when too many counts are running, reaches the caller as itself.
  @Test
  void anAlertMissingByNameIsAnsweredNotFoundByItsStatusRoutes() {
    String missing = BASE + "/name/no_such_alert_" + System.nanoTime();
    for (String route : List.of("/eventsRecord", "/diagnosticInfo")) {
      assertNotFound(() -> get(missing + route, "15"), route + " answered a missing alert");
    }
  }

  private static void assertChangeEventsHaveNoEntity(List<JsonNode> events) {
    assertFalse(events.isEmpty(), "the alert listed no events");
    for (JsonNode event : events) {
      assertFalse(event.has("entity"), "listed event still embeds the entity: " + event);
      assertTrue(event.has("changeDescription"), "the alert page shows the change: " + event);
      assertTrue(event.has("entityType") && event.has("eventType") && event.has("timestamp"));
    }
  }

  // Every other test's change events are unread by this alert too.
  private static List<JsonNode> withId(JsonNode events, String id) {
    return elements(events).filter(event -> id.equals(event.path("id").asText())).toList();
  }

  // A description change: the alert page shows what changed.
  private static String ownEvent(TestNamespace ns) {
    return FixtureEvents.ownEvent(FixtureEvents.tableEvents().get(1), table(ns));
  }

  private static String table(TestNamespace ns) {
    return ns.prefix("orders");
  }

  private static List<JsonNode> failedChangeEvents(EventSubscription alert) throws Exception {
    return rows(BASE + "/id/" + alert.getId() + "/failedEvents").stream()
        .map(row -> row.get("changeEvent"))
        .toList();
  }

  private static List<JsonNode> typedEventData(EventSubscription alert) throws Exception {
    return rows(BASE + "/id/" + alert.getId() + "/listEvents").stream()
        .flatMap(row -> elements(row.get("data")))
        .map(AlertListingLimitsIT::changeEventOf)
        .toList();
  }

  // A failed row wraps its change event; a delivered row is the change event itself.
  private static JsonNode changeEventOf(JsonNode data) {
    return data.has("changeEvent") ? data.get("changeEvent") : data;
  }

  private static List<String> listingsOf(EventSubscription alert) {
    String byId = BASE + "/id/" + alert.getId();
    String byName = BASE + "/name/" + alert.getFullyQualifiedName();
    return List.of(
        byId + "/listEvents",
        byId + "/diagnosticInfo",
        byName + "/diagnosticInfo",
        byId + "/failedEvents",
        byName + "/failedEvents",
        BASE + "/listAllFailedEvents",
        byId + "/listSuccessfullySentChangeEvents",
        byName + "/listSuccessfullySentChangeEvents");
  }

  private static List<String> diagnosticsOf(EventSubscription alert) {
    return List.of(
        BASE + "/id/" + alert.getId() + "/diagnosticInfo",
        BASE + "/name/" + alert.getFullyQualifiedName() + "/diagnosticInfo");
  }

  private static List<JsonNode> rows(String path) throws Exception {
    JsonNode answer = JsonUtils.readTree(get(path, "50"));
    return elements(answer.has("data") ? answer.get("data") : answer).toList();
  }

  private static Stream<JsonNode> elements(JsonNode array) {
    return StreamSupport.stream(array.spliterator(), false);
  }

  private static String get(String path, String limit) throws Exception {
    return get(path, limit, 0);
  }

  private static String get(String path, String limit, int offset) throws Exception {
    return SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            path,
            null,
            RequestOptions.builder()
                .queryParam("limit", limit)
                .queryParam("paginationOffset", String.valueOf(offset))
                .build());
  }

  /**
   * The diagnostics page that lists the event. Unread events are listed newest first, so events
   * other tests write after this one push it to a later page: follow the pages until it appears.
   */
  private static JsonNode pageHolding(String path, String id) throws Exception {
    JsonNode found = null;
    int offset = 0;
    boolean morePages = true;
    while (found == null && morePages) {
      JsonNode page = JsonUtils.readTree(get(path, "50", offset));
      JsonNode events = page.get("totalUnprocessedEventsList");
      found = withId(events, id).isEmpty() ? null : page;
      offset += events.size();
      morePages = !events.isEmpty();
    }
    assertNotNull(found, "no diagnostics page lists event " + id);
    return found;
  }

  private static EventSubscription webhookAlert(
      TestNamespace ns, String name, RecordingReceiver receiver) {
    return webhookAlert(ns, name, receiver, "/webhook");
  }

  private static EventSubscription webhookAlert(
      TestNamespace ns, String name, RecordingReceiver receiver, String path) {
    return AlertFixtures.tableAlert(
        ns, name, null, List.of(AlertFixtures.external(WEBHOOK, receiver.url(path))), table(ns));
  }
}
