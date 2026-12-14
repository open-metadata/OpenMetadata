package org.openmetadata.it.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.tests.alerts.AlertFixtures;
import org.openmetadata.it.tests.alerts.RecordingReceiver;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * The operator endpoint for change event consumers: it lists the system consumers and every alert,
 * a paused alert sends nothing while its events wait, and resuming it sends them. Only an admin may
 * list or steer consumers.
 */
@ExtendWith(TestNamespaceExtension.class)
class ChangeEventConsumerResourceIT {
  private static final String CONSUMERS = "/v1/events/consumers";
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  private RecordingReceiver receiver;

  @BeforeEach
  void start() throws Exception {
    receiver = new RecordingReceiver();
  }

  @AfterEach
  void stop() {
    receiver.close();
  }

  @Test
  void theListShowsTheSystemConsumersAndEveryAlert(TestNamespace ns) {
    EventSubscription alert = alert(ns, "listed", schema(ns).getFullyQualifiedName());

    Awaitility.await("the alert listed")
        .atMost(Duration.ofSeconds(30))
        .until(() -> keys().contains(alert.getId().toString()));
    Set<String> keys = keys();
    assertTrue(
        keys.containsAll(Set.of("system.auditLog", "system.governanceWorkflows")), keys.toString());
    JsonNode audit = consumer("system.auditLog");
    assertEquals("system", audit.path("priority").asText(), "the audit writer's priority");
    assertEquals("log", audit.path("kind").asText(), "the audit writer's kind");
    assertTrue(
        audit.path("runnable").asBoolean(false), "the answering server runs the audit writer");
  }

  // An unpaused alert on the same tables shows when the test's own table event was handled, so
  // the paused alert's silence is checked at that point rather than after a fixed wait. Both
  // alerts let through only the events of the test's own schema.
  @Test
  void aPausedAlertSendsNothingUntilItIsResumed(TestNamespace ns) {
    DatabaseSchema schema = schema(ns);
    EventSubscription paused = alert(ns, "paused", schema.getFullyQualifiedName());
    EventSubscription watching = alert(ns, "watching", schema.getFullyQualifiedName());
    String key = paused.getId().toString();
    Awaitility.await("both alerts listed")
        .atMost(Duration.ofSeconds(30))
        .until(() -> keys().containsAll(Set.of(key, watching.getId().toString())));

    JsonNode pausedView =
        call("PUT", CONSUMERS + "/" + key + "/pause", SdkClients.getAdminToken(), 200);
    assertTrue(pausedView.path("paused").asBoolean(), "the answer shows the alert paused");
    awaitNotRunning(key);
    long before = positionOf(key);
    String table = writeTable(ns, schema).getId().toString();
    awaitSent("/watching", table);

    assertEquals(0, sendsOf("/paused", table), "a paused alert sends nothing");
    assertEquals(before, positionOf(key), "its position stays");

    JsonNode resumed =
        call("PUT", CONSUMERS + "/" + key + "/resume", SdkClients.getAdminToken(), 200);
    assertFalse(resumed.path("paused").asBoolean(), "the answer shows the alert resumed");
    awaitSent("/paused", table);
  }

  @ParameterizedTest(name = "{0} {1}")
  @CsvSource({"GET, ''", "PUT, /system.auditLog/pause", "PUT, /system.auditLog/resume"})
  void aUserWhoIsNotAnAdminIsForbidden(String method, String path) {
    String user =
        JwtAuthProvider.tokenFor(
            "test@open-metadata.org", "test@open-metadata.org", new String[] {}, 600);
    call(method, CONSUMERS + path, user, 403);
  }

  @Test
  void pausingAnUnknownKeyIsNotFound() {
    call("PUT", CONSUMERS + "/no.such.consumer/pause", SdkClients.getAdminToken(), 404);
  }

  private EventSubscription alert(TestNamespace ns, String name, String scopeFqn) {
    return AlertFixtures.tableAlertScopedTo(
        ns,
        name,
        "alert",
        List.of(AlertFixtures.external(WEBHOOK, receiver.url("/" + name))),
        scopeFqn);
  }

  private static DatabaseSchema schema(TestNamespace ns) {
    return DatabaseSchemaTestFactory.createSimple(
        ns, DatabaseServiceTestFactory.createPostgres(ns));
  }

  private static Table writeTable(TestNamespace ns, DatabaseSchema schema) {
    return TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "waits");
  }

  private static long positionOf(String key) {
    JsonNode position = consumer(key).path("position");
    assertTrue(position.isNumber(), "the alert has a position: " + consumer(key));
    return position.asLong();
  }

  private void awaitSent(String path, String entityId) {
    Awaitility.await("the event of " + entityId + " sent to " + path)
        .atMost(Duration.ofMinutes(1))
        .until(() -> sendsOf(path, entityId) > 0);
  }

  // Only the sends about the test's own table: other tests' tables reach these alerts too.
  private long sendsOf(String path, String entityId) {
    return receiver.received().stream()
        .filter(send -> send.path().equals(path) && send.body().contains(entityId))
        .count();
  }

  private static void awaitNotRunning(String key) {
    Awaitility.await("no turn of " + key + " running")
        .atMost(Duration.ofSeconds(30))
        .until(() -> !consumer(key).path("running").asBoolean());
  }

  private static Set<String> keys() {
    return StreamSupport.stream(list().spliterator(), false)
        .map(consumer -> consumer.path("key").asText())
        .collect(Collectors.toSet());
  }

  private static JsonNode consumer(String key) {
    return StreamSupport.stream(list().spliterator(), false)
        .filter(consumer -> consumer.path("key").asText().equals(key))
        .findFirst()
        .orElseThrow();
  }

  private static JsonNode list() {
    return call("GET", CONSUMERS, SdkClients.getAdminToken(), 200).path("data");
  }

  private static JsonNode call(String method, String path, String token, int expected) {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(SdkClients.getServerUrl() + path))
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.noBody())
            .build();
    try {
      HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
      assertEquals(expected, response.statusCode(), method + " " + path + ": " + response.body());
      return response.body().isBlank()
          ? JsonUtils.readTree("{}")
          : JsonUtils.readTree(response.body());
    } catch (IOException failure) {
      throw new IllegalStateException(method + " " + path + " failed", failure);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(method + " " + path + " interrupted", interrupted);
    }
  }
}
