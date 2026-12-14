package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.ApiAssertions.assertBadRequest;
import static org.openmetadata.it.util.ApiAssertions.assertNotFound;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.openmetadata.it.alerts.AlertScope;
import org.openmetadata.it.alerts.AlertTrail;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.events.AlertFilteringInput;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.Argument;
import org.openmetadata.schema.entity.events.ArgumentsInput;
import org.openmetadata.schema.entity.events.Effect;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Alert event listings answer a bounded number of rows, and never the entity each event holds. The
 * server's runtime runs each alert, which lets through only the description changes of the tables
 * in the test's own schema, so every event an alert lists is one of the test's.
 */
@ExtendWith(TestNamespaceExtension.class)
class AlertListingLimitsIT {

  private static final String BASE = "/v1/events/subscriptions";
  private static final String OVER_THE_LIMIT = "1001";
  private static final String A_PAGE = "50";
  // Unread pages run newest first, other tests' events among them: the widest page a listing
  // allows keeps the test's own event on it.
  private static final String WIDEST_PAGE = "1000";
  private static final int ONE_DAY_SECONDS = 86400;
  private static final String DESCRIPTION = "Customer orders, one row per order";

  @Test
  void everyListingRefusesMoreRowsThanTheLimit(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert =
          updatesAlert(ns, AlertScope.of(ns), "listing_limit", receiver.url("/webhook"));

      assertAll(
          listingsOf(alert).stream()
              .<Executable>map(
                  path ->
                      () ->
                          assertBadRequest(
                              () -> get(path, OVER_THE_LIMIT), path + " accepted limit=1001")));
    }
  }

  @Test
  void listedEventsCarryWhatTheAlertPageShowsButNotTheEntity(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      receiver.answer("/failing", 500);
      AlertScope scope = AlertScope.of(ns);
      EventSubscription delivered =
          updatesAlert(ns, scope, "listing_delivered", receiver.url("/webhook"));
      EventSubscription failed =
          updatesAlert(ns, scope, "listing_failed", receiver.url("/failing"));

      Table table = AlertScope.describe(scope.table(ns, "listed"), DESCRIPTION);
      AlertTrail.awaitOnRecord(delivered.getId(), table.getId());
      AlertTrail.awaitOnRecord(failed.getId(), table.getId());

      assertShowsTheChangeWithoutTheEntity(
          rows(BASE + "/id/" + delivered.getId() + "/listSuccessfullySentChangeEvents"));
      assertShowsTheChangeWithoutTheEntity(failedChangeEvents(failed));
      assertShowsTheChangeWithoutTheEntity(typedEventData(delivered));
      assertShowsTheChangeWithoutTheEntity(typedEventData(failed));
    }
  }

  // A page of unread events can hold other tests' events; only the alert's relevant ones are its
  // own, and no listed event of either list embeds its entity.
  @Test
  void unreadEventsInDiagnosticsAreMatchedButListedWithoutTheEntity(TestNamespace ns)
      throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      AlertScope scope = AlertScope.of(ns);
      EventSubscription alert = updatesAlert(ns, scope, "listing_unread", receiver.url("/webhook"));
      QuietAlert.pause(alert);

      AlertScope.describe(scope.table(ns, "unread"), DESCRIPTION);
      awaitOneRelevantUnread(alert);

      JsonNode byId = diagnostics(BASE + "/id/" + alert.getId());
      JsonNode byName = diagnostics(BASE + "/name/" + alert.getFullyQualifiedName());
      assertShowsTheChangeWithoutTheEntity(elements(byId.get("relevantUnprocessedEventsList")));
      assertShowsTheChangeWithoutTheEntity(elements(byName.get("relevantUnprocessedEventsList")));
      assertNoneEmbedsTheEntity(elements(byId.get("totalUnprocessedEventsList")));
      assertNoneEmbedsTheEntity(elements(byName.get("totalUnprocessedEventsList")));
    }
  }

  // A typed refusal, such as a 429 when too many counts are running, reaches the caller as itself.
  @Test
  void anAlertMissingByNameIsAnsweredNotFoundByItsStatusRoutes() {
    String missing = BASE + "/name/no_such_alert_" + UUID.randomUUID();
    assertAll(
        Stream.of("/eventsRecord", "/diagnosticInfo")
            .<Executable>map(
                route ->
                    () ->
                        assertNotFound(
                            () -> get(missing + route, "15"),
                            route + " answered a missing alert")));
  }

  private static void assertShowsTheChangeWithoutTheEntity(List<JsonNode> events) {
    assertNoneEmbedsTheEntity(events);
    assertTrue(
        events.stream().allMatch(event -> event.has("changeDescription")),
        "the alert page shows the change: " + events);
    assertTrue(
        events.stream()
            .allMatch(
                event ->
                    event.has("entityType") && event.has("eventType") && event.has("timestamp")),
        "the alert page shows what changed and when: " + events);
  }

  private static void assertNoneEmbedsTheEntity(List<JsonNode> events) {
    assertFalse(events.isEmpty(), "the alert listed no events");
    assertEquals(
        List.of(),
        events.stream().filter(event -> event.has("entity")).toList(),
        "listed events that still embed the entity");
  }

  private static void awaitOneRelevantUnread(EventSubscription alert) {
    Awaitility.await("the description change unread by " + alert.getName())
        .atMost(Duration.ofSeconds(90))
        .pollInterval(Duration.ofMillis(500))
        .until(
            () -> AlertTrail.diagnostics(alert.getId(), 1).getRelevantUnprocessedEventsCount(),
            unread -> unread == 1L);
  }

  private static List<JsonNode> failedChangeEvents(EventSubscription alert) throws Exception {
    return rows(BASE + "/id/" + alert.getId() + "/failedEvents").stream()
        .map(row -> row.get("changeEvent"))
        .toList();
  }

  private static List<JsonNode> typedEventData(EventSubscription alert) throws Exception {
    return rows(BASE + "/id/" + alert.getId() + "/listEvents").stream()
        .flatMap(row -> elements(row.get("data")).stream())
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

  private static JsonNode diagnostics(String alertPath) throws Exception {
    return JsonUtils.readTree(get(alertPath + "/diagnosticInfo", WIDEST_PAGE));
  }

  private static List<JsonNode> rows(String path) throws Exception {
    JsonNode answer = JsonUtils.readTree(get(path, A_PAGE));
    return elements(answer.has("data") ? answer.get("data") : answer);
  }

  private static List<JsonNode> elements(JsonNode array) {
    return StreamSupport.stream(array.spliterator(), false).toList();
  }

  private static String get(String path, String limit) throws Exception {
    return SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            path,
            null,
            RequestOptions.builder().queryParam("limit", limit).build());
  }

  // Description changes only: a created table's event carries no change for the page to show.
  private static EventSubscription updatesAlert(
      TestNamespace ns, AlertScope scope, String name, String endpoint) {
    CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix(name))
            .withAlertType(AlertType.NOTIFICATION)
            .withResources(List.of(Entity.TABLE))
            .withInput(
                new AlertFilteringInput()
                    .withFilters(
                        List.of(
                            filter("filterByFqn", "fqnList", scope.fqn()),
                            filter("filterByEventType", "eventTypeList", "entityUpdated"))))
            .withEnabled(true)
            .withBatchSize(100)
            .withPollInterval(ONE_DAY_SECONDS)
            .withDestinations(List.of(AlertFixtures.external(WEBHOOK, endpoint)));
    return SdkClients.adminClient().eventSubscriptions().create(request);
  }

  private static ArgumentsInput filter(String name, String argument, String value) {
    return new ArgumentsInput()
        .withName(name)
        .withEffect(Effect.INCLUDE)
        .withArguments(List.of(new Argument().withName(argument).withInput(List.of(value))));
  }
}
