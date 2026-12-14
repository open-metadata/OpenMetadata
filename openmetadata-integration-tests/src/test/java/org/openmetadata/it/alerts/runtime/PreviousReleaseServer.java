package org.openmetadata.it.alerts.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * A server of the previous release, from its published image, on a scratch database and the
 * suite's search cluster under an alias of its own. It reaches the suite's containers and this
 * host's receivers through the Docker host gateway.
 */
final class PreviousReleaseServer implements AutoCloseable {
  static final DockerImageName IMAGE =
      DockerImageName.parse("docker.getcollate.io/openmetadata/server:2.1.1");
  private static final String GATEWAY = "host.docker.internal";
  private static final String HOST_GATEWAY = "host-gateway";
  private static final int HTTP = 8585;
  private static final int ADMIN = 8586;
  private static final Duration STARTUP = Duration.ofMinutes(5);
  private static final HttpClient CLIENT = HttpClient.newHttpClient();

  private final GenericContainer<?> server;
  private final String token;

  private PreviousReleaseServer(GenericContainer<?> server, String token) {
    this.server = server;
    this.token = token;
  }

  /** Where the old server and its receivers meet this host. */
  record Setup(ScratchDatabase.Named database, String searchAlias, String fernetKey, String host) {}

  /** Builds the previous release's schema on the database with its own migration command. */
  static void migrate(Setup setup) {
    try (GenericContainer<?> ops =
        container(setup)
            .withCommand("-c", "./bootstrap/openmetadata-ops.sh migrate")
            .withStartupCheckStrategy(
                new OneShotStartupCheckStrategy().withTimeout(Duration.ofMinutes(10)))) {
      ops.start();
    }
  }

  /** Starts the old server on the migrated database and signs in as its admin. */
  static PreviousReleaseServer start(Setup setup) {
    GenericContainer<?> server =
        container(setup)
            .withExposedPorts(HTTP, ADMIN)
            .waitingFor(
                Wait.forHttp("/healthcheck")
                    .forPort(ADMIN)
                    .forStatusCode(200)
                    .withStartupTimeout(STARTUP));
    server.start();
    return new PreviousReleaseServer(server, signIn(base(server)));
  }

  /**
   * A webhook alert on glossaries that polls every two seconds, so the old server sends while
   * it runs alone.
   */
  void createAlert(String name, String endpoint) {
    Map<String, Object> destination =
        Map.of("category", "External", "type", "Webhook", "config", Map.of("endpoint", endpoint));
    Map<String, Object> alert = new HashMap<>();
    alert.put("name", name);
    alert.put("alertType", "Notification");
    alert.put("resources", List.of("glossary"));
    alert.put("destinations", List.of(destination));
    alert.put("enabled", true);
    alert.put("batchSize", 10);
    alert.put("pollInterval", 2);
    call(base(server), token, "POST", "/api/v1/events/subscriptions", alert);
  }

  UUID createGlossary(String name) {
    return createGlossary(base(server), token, name);
  }

  /** Stops the server as an orchestrator does, letting it shut down. */
  void stop() {
    server.stop();
  }

  @Override
  public void close() {
    server.stop();
  }

  static UUID createGlossary(URI base, String token, String name) {
    Map<String, Object> glossary =
        Map.of("name", name, "description", "Written during a rolling update");
    return UUID.fromString(
        call(base, token, "POST", "/api/v1/glossaries", glossary).path("id").asText());
  }

  private static GenericContainer<?> container(Setup setup) {
    ScratchDatabase.Named database = setup.database();
    boolean mysql = ScratchDatabase.dialect() == ConnectionType.MYSQL;
    ElasticSearchConfiguration search =
        TestSuiteBootstrap.createApplicationConfigCopy().getElasticSearchConfiguration();
    Map<String, String> env = new HashMap<>();
    env.put("DB_DRIVER_CLASS", mysql ? "com.mysql.cj.jdbc.Driver" : "org.postgresql.Driver");
    env.put("DB_SCHEME", mysql ? "mysql" : "postgresql");
    env.put("DB_HOST", GATEWAY);
    env.put("DB_PORT", String.valueOf(database.port()));
    env.put("OM_DATABASE", database.name());
    env.put("DB_USER", database.user());
    env.put("DB_USER_PASSWORD", database.password());
    env.put(
        "DB_PARAMS",
        mysql ? "allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=UTC" : "sslmode=disable");
    env.put("SEARCH_TYPE", search.getSearchType().value());
    env.put("ELASTICSEARCH_HOST", GATEWAY);
    env.put("ELASTICSEARCH_PORT", String.valueOf(search.getPort()));
    env.put("ELASTICSEARCH_SCHEME", search.getScheme());
    env.put("ELASTICSEARCH_CLUSTER_ALIAS", setup.searchAlias());
    env.put("FERNET_KEY", setup.fernetKey());
    env.put("PIPELINE_SERVICE_CLIENT_ENABLED", "false");
    env.put("OPENMETADATA_HEAP_OPTS", "-Xmx1G -Xms512m");
    return new GenericContainer<>(IMAGE)
        .withEnv(env)
        .withExtraHost(GATEWAY, HOST_GATEWAY)
        .withExtraHost(setup.host(), HOST_GATEWAY);
  }

  private static URI base(GenericContainer<?> server) {
    return URI.create("http://" + server.getHost() + ":" + server.getMappedPort(HTTP));
  }

  // The release's default admin, whose password a sign-in sends base64 encoded.
  private static String signIn(URI base) {
    Map<String, Object> login =
        Map.of(
            "email",
            "admin@open-metadata.org",
            "password",
            Base64.getEncoder().encodeToString("admin".getBytes(StandardCharsets.UTF_8)));
    return call(base, null, "POST", "/api/v1/users/login", login).path("accessToken").asText();
  }

  static JsonNode call(URI base, String token, String method, String path, Object body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(base + path))
            .timeout(Duration.ofSeconds(60))
            .header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(JsonUtils.pojoToJson(body)));
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    try {
      HttpResponse<String> response =
          CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() / 100 != 2) {
        throw new AssertionError(
            method + " " + path + " answered " + response.statusCode() + ": " + response.body());
      }
      return JsonUtils.readTree(response.body());
    } catch (IOException failure) {
      throw new IllegalStateException(method + " " + path + " failed", failure);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(method + " " + path + " interrupted", interrupted);
    }
  }
}
