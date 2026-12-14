package org.openmetadata.it.util;

import com.fasterxml.jackson.core.type.TypeReference;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.openmetadata.schema.api.events.ChangeEventConsumer;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * The change event consumers as an operator sees and steers them, through {@code
 * /v1/events/consumers}: whether a consumer is listed, its position, whether a turn of it is
 * running, and pausing and resuming it. A server lists a new alert at its next scan, so every read
 * of one consumer waits for it to be listed.
 */
public final class EventConsumers {
  private static final String CONSUMERS = "/v1/events/consumers";
  private static final Duration LISTED_WITHIN = Duration.ofSeconds(30);
  private static final Duration TURN_OVER_WITHIN = Duration.ofSeconds(90);
  private static final Duration POLL = Duration.ofMillis(200);

  private EventConsumers() {}

  public static List<ChangeEventConsumer> list() {
    return http()
        .executeForType(
            HttpMethod.GET,
            CONSUMERS,
            null,
            new TypeReference<ResultList<ChangeEventConsumer>>() {})
        .getData();
  }

  public static Set<String> keys() {
    return list().stream().map(ChangeEventConsumer::getKey).collect(Collectors.toSet());
  }

  public static Optional<ChangeEventConsumer> find(String key) {
    return list().stream().filter(consumer -> consumer.getKey().equals(key)).findFirst();
  }

  public static ChangeEventConsumer awaitListed(String key) {
    return Awaitility.await(key + " listed")
        .pollInterval(POLL)
        .atMost(LISTED_WITHIN)
        .until(() -> find(key), Optional::isPresent)
        .orElseThrow();
  }

  public static ChangeEventConsumer awaitListed(UUID alertId) {
    return awaitListed(alertId.toString());
  }

  public static void awaitNotListed(UUID alertId) {
    String key = alertId.toString();
    Awaitility.await(key + " no longer listed")
        .pollInterval(POLL)
        .atMost(LISTED_WITHIN)
        .until(() -> find(key).isEmpty());
  }

  /** The position the consumer has committed; it has one once its first turn committed. */
  public static long position(UUID alertId) {
    String key = alertId.toString();
    return Awaitility.await("the position of " + key)
        .pollInterval(POLL)
        .atMost(LISTED_WITHIN)
        .until(() -> find(key).map(ChangeEventConsumer::getPosition), Optional::isPresent)
        .orElseThrow();
  }

  /** Pauses the consumer once it is listed; a turn of it already running finishes. */
  public static ChangeEventConsumer pause(String key) {
    awaitListed(key);
    return http()
        .execute(HttpMethod.PUT, CONSUMERS + "/" + key + "/pause", null, ChangeEventConsumer.class);
  }

  public static ChangeEventConsumer resume(String key) {
    return http()
        .execute(
            HttpMethod.PUT, CONSUMERS + "/" + key + "/resume", null, ChangeEventConsumer.class);
  }

  /** Waits until no server runs a turn of the consumer; one no longer listed runs none. */
  public static void awaitNotRunning(String key) {
    Awaitility.await("the running turn of " + key + " to be over")
        .pollInterval(POLL)
        .atMost(TURN_OVER_WITHIN)
        .until(() -> find(key).map(consumer -> !consumer.getRunning()).orElse(true));
  }

  /** Waits for a turn of the consumer to have ended on some server. */
  public static void awaitFirstTurn(String key) {
    Awaitility.await("the first turn of " + key)
        .pollInterval(Duration.ofSeconds(1))
        .atMost(Duration.ofSeconds(60))
        .until(() -> find(key).map(ChangeEventConsumer::getLastTurnEndedAt).isPresent());
  }

  private static HttpClient http() {
    return SdkClients.adminClient().getHttpClient();
  }
}
