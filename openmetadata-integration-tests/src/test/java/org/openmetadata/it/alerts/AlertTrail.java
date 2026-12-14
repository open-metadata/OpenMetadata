package org.openmetadata.it.alerts;

import com.fasterxml.jackson.core.type.TypeReference;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.schema.api.events.AlertSchedulingInfo;
import org.openmetadata.schema.api.events.EventSubscriptionDiagnosticInfo;
import org.openmetadata.schema.api.events.EventsRecord;
import org.openmetadata.schema.entity.events.FailedEventResponse;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * What the server's own turns of an alert left on record, read as an operator reads it: through
 * the alert's endpoints. Only the rows a deleted alert leaves behind, which no endpoint serves, are
 * read through the suite's own handle, by the alert's id.
 */
public final class AlertTrail {
  private static final String BY_ID = "/v1/events/subscriptions/id/";
  private static final int EVERY_ROW = 1000;
  private static final Duration ON_RECORD_WITHIN = Duration.ofSeconds(90);
  private static final Duration POLL = Duration.ofMillis(500);

  private AlertTrail() {}

  public static EventsRecord eventsRecord(UUID alertId) {
    return http()
        .execute(HttpMethod.GET, BY_ID + alertId + "/eventsRecord", null, EventsRecord.class);
  }

  public static EventSubscriptionDiagnosticInfo diagnostics(UUID alertId, int limit) {
    return http()
        .execute(
            HttpMethod.GET,
            BY_ID + alertId + "/diagnosticInfo?limit=" + limit,
            null,
            EventSubscriptionDiagnosticInfo.class);
  }

  public static AlertSchedulingInfo scheduling(UUID alertId) {
    return http()
        .execute(HttpMethod.GET, BY_ID + alertId + "/scheduling", null, AlertSchedulingInfo.class);
  }

  /** The alert's failure rows, newest first. */
  public static List<FailedEventResponse> failures(UUID alertId) {
    return http()
        .executeForType(
            HttpMethod.GET,
            BY_ID + alertId + "/failedEvents?limit=" + EVERY_ROW,
            null,
            new TypeReference<List<FailedEventResponse>>() {});
  }

  /** The change events the alert delivered. */
  public static List<ChangeEvent> delivered(UUID alertId) {
    return http()
        .executeForType(
            HttpMethod.GET,
            BY_ID + alertId + "/listSuccessfullySentChangeEvents?limit=" + EVERY_ROW,
            null,
            new TypeReference<List<ChangeEvent>>() {});
  }

  /** The alert's destinations, each with the status the server keeps for it. */
  public static List<SubscriptionDestination> destinations(UUID alertId) {
    return http()
        .executeForType(
            HttpMethod.GET,
            BY_ID + alertId + "/destinations",
            null,
            new TypeReference<List<SubscriptionDestination>>() {});
  }

  /**
   * Waits until a turn of the alert committed what it did with an event about the entity: the
   * event is on record as delivered or as failed. Everything that turn sent for the event was sent
   * before it committed.
   */
  public static void awaitOnRecord(UUID alertId, UUID entityId) {
    Awaitility.await("an event about " + entityId + " on record for alert " + alertId)
        .atMost(ON_RECORD_WITHIN)
        .pollInterval(POLL)
        .until(() -> onRecord(alertId, entityId));
  }

  private static boolean onRecord(UUID alertId, UUID entityId) {
    Stream<ChangeEvent> delivered = delivered(alertId).stream();
    Stream<ChangeEvent> failed =
        failures(alertId).stream().map(FailedEventResponse::getChangeEvent);
    return Stream.concat(delivered, failed)
        .anyMatch(event -> event != null && entityId.equals(event.getEntityId()));
  }

  /**
   * The rows an alert's turns write, under its id: its position and counters, its delivered and
   * failure rows, and its claim. A deleted alert's rows are the subject, so they are read directly.
   */
  public static int rowsOf(UUID alertId) {
    String id = alertId.toString();
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT (SELECT COUNT(*) FROM change_event_consumers WHERE id = :id)"
                            + " + (SELECT COUNT(*) FROM successful_sent_change_events"
                            + " WHERE event_subscription_id = :id)"
                            + " + (SELECT COUNT(*) FROM consumers_dlq WHERE id = :id)"
                            + " + (SELECT COUNT(*) FROM consumer_claim WHERE consumerKey = :id)")
                    .bind("id", id)
                    .mapTo(Integer.class)
                    .one());
  }

  private static HttpClient http() {
    return SdkClients.adminClient().getHttpClient();
  }
}
