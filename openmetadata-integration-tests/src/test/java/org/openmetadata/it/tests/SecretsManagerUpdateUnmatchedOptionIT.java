package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.ConnectionSecretsMigrationFixtures.write;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.services.CreatePipelineService;
import org.openmetadata.schema.api.services.CreatePipelineService.PipelineServiceType;
import org.openmetadata.schema.services.connections.pipeline.DatabricksPipelineConnection;
import org.openmetadata.schema.type.PipelineConnection;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.secrets.SecretsManagerFactory;
import org.openmetadata.service.secrets.SecretsManagerUpdateService;
import org.slf4j.LoggerFactory;

/**
 * A service saved before its secret-bearing {@code oneOf} had to match one option can hold a value
 * with a key no option declares, stored in plain text. {@code migrate} repairs it the way editing
 * and saving the connection does, so the service can be updated again and its secret is encrypted,
 * and logs the names of the keys it removed. A value it cannot repair stays as it is.
 */
// Runs migrate's secrets update, which rewrites every stored service, bot user, ingestion
// pipeline and workflow through the server's own repositories; it has no scoped entry point and
// no DAO parameter, so it cannot be pointed at copy tables
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class SecretsManagerUpdateUnmatchedOptionIT {
  private static final String TOKEN = "legacy-unmatched-option-token";
  private static final String EXTRA = "legacy-unmatched-option-extra";
  private static final String AUTH_TYPE = "/connection/config/authType";
  private static final String SERVICES = "/v1/services/pipelineServices/";
  private static final Pattern SUMMARY =
      Pattern.compile("^Secrets update finished: (\\d+) repaired .*, (\\d+) could not be updated");

  @Test
  void migrateRepairsAStoredValueWithAKeyNoOptionDeclares(TestNamespace ns) {
    final String id = databricksService(ns, "repairable");
    storeAuthType(id, Map.of("token", TOKEN, "extraKey", EXTRA));
    assertEquals(
        400, assertThrows(OpenMetadataException.class, () -> describe(id)).getStatusCode());

    final List<ILoggingEvent> logged = runMigrateSecretsUpdate();
    forgetCached(id);

    final String name = JsonUtils.readTree(stored(id)).path("name").asText();
    assertTrue(
        logged.stream()
            .anyMatch(
                event ->
                    event.getLevel() == Level.WARN
                        && event
                            .getFormattedMessage()
                            .equals(
                                "Upgrade removed keys [extraKey] that no option of [authType]"
                                    + " declares from pipelineService ["
                                    + name
                                    + "]")),
        "one WARN line names the removed key");
    assertTrue(Integer.parseInt(summary(logged).group(1)) >= 1, "the summary counts the repair");
    assertNoValueLogged(logged);

    final JsonNode authType = JsonUtils.readTree(stored(id)).at(AUTH_TYPE);
    assertEquals(1, authType.size(), "keys no option declares are dropped");
    final String token = authType.path("token").asText();
    assertTrue(Fernet.isTokenized(token), "still plain text");
    assertEquals(TOKEN, Fernet.getInstance().decrypt(token));
    assertEquals("repaired", describe(id).path("description").asText());
    assertEquals(
        TOKEN,
        JsonUtils.valueToTree(SdkClients.botClient().pipelineServices().get(id))
            .at(AUTH_TYPE + "/token")
            .asText());
  }

  @Test
  void migrateLeavesAStoredValueItCannotRepairAsItIs(TestNamespace ns) {
    final String id = databricksService(ns, "unrepairable");
    storeAuthType(id, List.of(Map.of("token", TOKEN)));
    final JsonNode before = JsonUtils.readTree(stored(id));

    final List<ILoggingEvent> logged = runMigrateSecretsUpdate();
    forgetCached(id);

    assertEquals(before, JsonUtils.readTree(stored(id)));
    final String name = before.path("name").asText();
    assertTrue(
        logged.stream()
            .map(ILoggingEvent::getFormattedMessage)
            .anyMatch(line -> line.contains("[" + name + "]") && line.contains("[authType]")),
        "the row it cannot repair is logged with its entity and property");
    assertTrue(
        Integer.parseInt(summary(logged).group(2)) >= 1, "the summary counts the row left as is");
    assertNoValueLogged(logged);
    final String masked =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, SERVICES + id + "?fields=connection", null);
    assertFalse(masked.contains(TOKEN), "a person reads the stored value masked");
  }

  /** Runs the secrets update that {@code migrate} runs and returns what it logged. */
  private static List<ILoggingEvent> runMigrateSecretsUpdate() {
    final Logger logger = (Logger) LoggerFactory.getLogger(SecretsManagerUpdateService.class);
    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      new SecretsManagerUpdateService(SecretsManagerFactory.getSecretsManager(), "openmetadata")
          .updateEntities();
    } finally {
      logger.detachAppender(appender);
    }
    return List.copyOf(appender.list);
  }

  private static Matcher summary(List<ILoggingEvent> logged) {
    return logged.stream()
        .map(ILoggingEvent::getFormattedMessage)
        .map(SUMMARY::matcher)
        .filter(Matcher::find)
        .findFirst()
        .orElseThrow(() -> new AssertionError("the secrets update ends with a summary line"));
  }

  private static void assertNoValueLogged(List<ILoggingEvent> logged) {
    logged.stream()
        .map(ILoggingEvent::getFormattedMessage)
        .forEach(
            line -> {
              assertFalse(line.contains(TOKEN), line);
              assertFalse(line.contains(EXTRA), line);
            });
  }

  private static JsonNode describe(String id) {
    final JsonNode patch =
        JsonUtils.readTree("[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"repaired\"}]");
    return write(HttpMethod.PATCH, SERVICES + id, patch);
  }

  private static String databricksService(TestNamespace ns, String name) {
    final CreatePipelineService request =
        new CreatePipelineService()
            .withName(ns.prefix(name + "_" + UUID.randomUUID().toString().substring(0, 8)))
            .withServiceType(PipelineServiceType.DatabricksPipeline)
            .withConnection(
                new PipelineConnection()
                    .withConfig(
                        new DatabricksPipelineConnection()
                            .withHostPort("databricks.example:443")
                            .withAuthType(Map.of("token", "valid-token"))));
    final String id =
        SdkClients.adminClient().pipelineServices().create(request).getId().toString();
    ns.trackRoot(Entity.PIPELINE_SERVICE, UUID.fromString(id));
    return id;
  }

  /** Writes the value as a release that did not check it stored it: as sent, in plain text. */
  private static void storeAuthType(String id, Object authType) {
    final ObjectNode legacy = (ObjectNode) JsonUtils.readTree(stored(id));
    ((ObjectNode) legacy.at("/connection/config")).set("authType", JsonUtils.valueToTree(authType));
    final String value =
        TestSuiteBootstrap.getConnectionType() == ConnectionType.POSTGRES
            ? "CAST(:json AS jsonb)"
            : ":json";
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate(
                        "UPDATE pipeline_service_entity SET json = " + value + " WHERE id = :id")
                    .bind("id", id)
                    .bind("json", legacy.toString())
                    .execute());
    forgetCached(id);
  }

  /** {@code migrate} runs in its own process; here the server shares its entity cache. */
  private static void forgetCached(String id) {
    final String name = JsonUtils.readTree(stored(id)).path("fullyQualifiedName").asText();
    EntityRepository.invalidateCacheForEntity(Entity.PIPELINE_SERVICE, UUID.fromString(id), name);
  }

  private static String stored(String id) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT json FROM pipeline_service_entity WHERE id = :id")
                    .bind("id", id)
                    .mapTo(String.class)
                    .one());
  }
}
