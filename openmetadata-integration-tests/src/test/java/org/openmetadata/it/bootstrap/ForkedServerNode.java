/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.it.bootstrap;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.MINUTES;
import static java.util.concurrent.TimeUnit.SECONDS;

import io.dropwizard.testing.ResourceHelpers;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.openmetadata.it.bootstrap.ForkedServerConfig.Ports;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.util.OpenMetadataOperations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A second OpenMetadata server in its own JVM, sharing the suite's database and search and, in the
 * Redis lane, its Redis. It shares no static with the suite's server. {@code SessionMultiNodeCluster}
 * runs both apps in one JVM, where {@code Credentials}, the cache bundle, the entity registry and the
 * Jersey filter choice are process-wide, so a cross-node credential test can pass for the wrong
 * reason. A forked JVM shares only the backing services, which is the production topology.
 *
 * <p><b>Keys.</b> The signing key files, key id, issuer and Fernet key are copied into the node's
 * yaml from the suite's own configuration object, so the node accepts every token the suite server
 * mints and decrypts every secret it stores. {@link #start} also fails when the two servers publish
 * different JWKS documents.
 *
 * <p><b>Ports.</b> Two free ports are probed and released just before the launch. When the process
 * dies before it is ready, which is how a port taken in between shows up, the launch is retried with
 * new ports, at most {@value #LAUNCH_ATTEMPTS} times.
 *
 * <p><b>Lifetime.</b> Close the node in {@code @AfterAll}. A shutdown hook closes nodes still open
 * when the test JVM exits normally or is terminated. When the test JVM is killed outright,
 * {@link ForkedServerLauncher} notices that its parent is gone within about a second and halts.
 *
 * <p><b>Cost.</b> One server boot per node, expected at 30 to 60 s, so the classes that use it run
 * in the multi-node and scale lanes only.
 */
public final class ForkedServerNode implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(ForkedServerNode.class);
  private static final int LAUNCH_ATTEMPTS = 3;
  private static final Duration READINESS_TIMEOUT = Duration.ofSeconds(120);
  private static final Duration MIGRATION_TIMEOUT = Duration.ofMinutes(10);
  private static final Duration SCRAPE_TIMEOUT = Duration.ofSeconds(10);
  private static final long FORCE_AFTER_SECONDS = 10;
  private static final AtomicInteger SEQUENCE = new AtomicInteger();
  private static final Set<ForkedServerNode> OPEN = ConcurrentHashMap.newKeySet();
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  static {
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(() -> OPEN.forEach(ForkedServerNode::close), "forked-node-cleanup"));
  }

  /**
   * Per-node overrides: the {@code credentialVerification:} block, such as the sweep cadence, and
   * the Fernet key list. A null {@code fernetKey} keeps the suite's own key.
   */
  public record Settings(
      Map<String, String> credentialVerification,
      String fernetKey,
      Database database,
      String searchAlias,
      Map<String, String> hosts,
      Integer poolSize) {
    public static final Settings DEFAULT = new Settings(Map.of(), null, null, null, Map.of(), null);

    public Settings withCredentialVerification(String key, String value) {
      Map<String, String> merged = new TreeMap<>(credentialVerification);
      merged.put(key, value);
      return new Settings(Map.copyOf(merged), fernetKey, database, searchAlias, hosts, poolSize);
    }

    /** The node's {@code fernetConfiguration.fernetKey}: comma separated, the primary key first. */
    public Settings withFernetKey(String keys) {
      return new Settings(credentialVerification, keys, database, searchAlias, hosts, poolSize);
    }

    /** A database of the node's own in place of the suite's. */
    public Settings onDatabase(Database own) {
      return new Settings(credentialVerification, fernetKey, own, searchAlias, hosts, poolSize);
    }

    /**
     * A name the node resolves to this address, for an endpoint a container reaches under the same
     * name through the Docker host gateway. The node then resolves names from a hosts file of its
     * own, holding these, localhost and this host's name.
     */
    public Settings resolving(String name, String address) {
      Map<String, String> merged = new TreeMap<>(hosts);
      merged.put(name, address);
      return new Settings(
          credentialVerification, fernetKey, database, searchAlias, Map.copyOf(merged), poolSize);
    }

    /**
     * The node's database pool size in place of the small default, for a node that must run like
     * the suite's server: the consumer runtime sizes its workers from the pool.
     */
    public Settings withPoolSize(int size) {
      return new Settings(credentialVerification, fernetKey, database, searchAlias, hosts, size);
    }

    /** The search cluster alias, so a node on its own database keeps its documents apart. */
    public Settings withSearchAlias(String alias) {
      return new Settings(credentialVerification, fernetKey, database, alias, hosts, poolSize);
    }
  }

  /** Where a node's own database is, as a server on this host reaches it. */
  public record Database(String url, String user, String password) {}

  private final int number;
  private final Ports ports;
  private final Process process;
  private final AtomicBoolean closed = new AtomicBoolean();

  private ForkedServerNode(int number, Ports ports, Process process) {
    this.number = number;
    this.ports = ports;
    this.process = process;
  }

  public static ForkedServerNode start(Settings settings) {
    int number = SEQUENCE.incrementAndGet();
    for (int attempt = 1; ; attempt++) {
      try {
        return launch(number, settings);
      } catch (ProcessExitedEarly exited) {
        if (attempt == LAUNCH_ATTEMPTS) {
          throw new IllegalStateException(
              "Forked node " + number + " exited before it was ready, see " + logPath(number),
              exited);
        }
        LOG.warn(
            "Forked node {} exited before it was ready (attempt {}), retrying", number, attempt);
      }
    }
  }

  /**
   * Runs this build's migrations against the settings' database in a JVM of its own, as an upgrade
   * runs them while servers of the previous release still serve, and waits for them to finish.
   */
  public static void migrate(Settings settings) {
    int number = SEQUENCE.incrementAndGet();
    Path log = ForkedJvm.logFile("forked-migrate-" + number + ".log");
    Process process =
        ForkedJvm.launch(
            OpenMetadataOperations.class.getName(),
            List.of("-c", writeYaml(number, freePorts(), settings).toString(), "migrate"),
            Map.of("user.timezone", "UTC"),
            log);
    try {
      boolean finished = process.waitFor(MIGRATION_TIMEOUT.toMinutes(), MINUTES);
      if (!finished || process.exitValue() != 0) {
        process.destroyForcibly();
        throw new IllegalStateException("Migrations did not finish cleanly, see " + log);
      }
    } catch (InterruptedException interrupted) {
      process.destroyForcibly();
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while migrating", interrupted);
    }
  }

  /** The node's HTTP root, for example {@code http://localhost:41234}. Paths start with /api. */
  public URI apiBase() {
    return URI.create("http://localhost:" + ports.http());
  }

  /**
   * The sum of the values of the series called {@code name} in this node's {@code /prometheus}
   * output whose labels include every given key and value, for example
   * {@code metric("om_credential_reads_total", "reason", "miss")}. The name is the exported one:
   * dots become underscores and a counter ends in {@code _total}. A name or label set that matches
   * no series fails, so a misspelled meter cannot read as zero.
   */
  public double metric(String name, String... tags) {
    return PrometheusText.sum(scrape(), name, tags);
  }

  /** The node's whole {@code /prometheus} text. */
  public String prometheus() {
    return scrape();
  }

  /** Stops the process, forcibly after {@value #FORCE_AFTER_SECONDS} s. Safe to call twice. */
  @Override
  public void close() {
    stopWithin(Duration.ofSeconds(FORCE_AFTER_SECONDS));
  }

  /**
   * Asks the process to stop and reports whether it exited by itself within {@code grace}, for a
   * test that reads what the server's shutdown hooks wrote. A process still alive after that is
   * killed, and the answer is false: its hooks may not have run.
   */
  public boolean stopWithin(final Duration grace) {
    boolean exitedByItself = !process.isAlive();
    if (closed.compareAndSet(false, true)) {
      OPEN.remove(this);
      process.destroy();
      try {
        exitedByItself = process.waitFor(grace.toMillis(), MILLISECONDS);
        if (!exitedByItself) {
          process.destroyForcibly().waitFor(FORCE_AFTER_SECONDS, SECONDS);
        }
      } catch (InterruptedException interrupted) {
        process.destroyForcibly();
        Thread.currentThread().interrupt();
      }
    }
    return exitedByItself;
  }

  /**
   * Freezes the process for this long, as a garbage collection pause or a stalled host does
   * ({@code SIGSTOP}), then lets it go on ({@code SIGCONT}). Its leases run out meanwhile.
   */
  public void pause(Duration frozen) {
    signal("-STOP");
    try {
      MILLISECONDS.sleep(frozen.toMillis());
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } finally {
      signal("-CONT");
    }
  }

  private void signal(String signal) {
    try {
      Process kill =
          new ProcessBuilder("kill", signal, String.valueOf(process.pid()))
              .redirectErrorStream(true)
              .start();
      if (!kill.waitFor(FORCE_AFTER_SECONDS, SECONDS) || kill.exitValue() != 0) {
        throw new IllegalStateException("kill " + signal + " failed for node " + number);
      }
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while signalling node " + number, interrupted);
    }
  }

  /** Kills the process at once, as a crash does: no shutdown hook runs. Safe to call twice. */
  public void kill() {
    if (closed.compareAndSet(false, true)) {
      OPEN.remove(this);
      try {
        process.destroyForcibly().waitFor(FORCE_AFTER_SECONDS, SECONDS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  /** CPU time the node's process has used, for load reports. */
  public Duration cpuTime() {
    return process.info().totalCpuDuration().orElse(Duration.ZERO);
  }

  private static ForkedServerNode launch(int number, Settings settings) {
    Ports ports = freePorts();
    Path log = logPath(number);
    Process process =
        ForkedJvm.launch(
            ForkedServerLauncher.class.getName(),
            List.of("server", writeYaml(number, ports, settings).toString()),
            systemProperties(number, settings),
            log);
    ForkedServerNode node = new ForkedServerNode(number, ports, process);
    OPEN.add(node);
    try {
      node.awaitReady();
      node.requireSameJwks();
    } catch (RuntimeException failure) {
      node.close();
      throw failure;
    }
    LOG.info("Forked node {} ready on {}", number, node.apiBase());
    return node;
  }

  private static Map<String, String> systemProperties(int number, Settings settings) {
    Map<String, String> properties = new TreeMap<>();
    properties.put(ForkedServerLauncher.PARENT_PID, String.valueOf(ProcessHandle.current().pid()));
    properties.put("OM_TEST_SUPPORT_SEARCH_ENABLED", "true");
    properties.put("user.timezone", "UTC");
    if (!settings.hosts().isEmpty()) {
      properties.put("jdk.net.hosts.file", writeHosts(number, settings.hosts()).toString());
    }
    return properties;
  }

  private static Path writeHosts(int number, Map<String, String> hosts) {
    StringBuilder lines = new StringBuilder("127.0.0.1 localhost\n::1 localhost\n");
    try {
      lines.append("127.0.0.1 ").append(InetAddress.getLocalHost().getHostName()).append('\n');
      hosts.forEach((name, address) -> lines.append(address).append(' ').append(name).append('\n'));
      return Files.writeString(ForkedJvm.logFile("forked-node-" + number + ".hosts"), lines);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static Path writeYaml(int number, Ports ports, Settings settings) {
    OpenMetadataApplicationConfig suite = TestSuiteBootstrap.createApplicationConfigCopy();
    Path baseYaml = Path.of(ResourceHelpers.resourceFilePath("openmetadata-secure-test.yaml"));
    try {
      String yaml =
          ForkedServerConfig.render(
              baseYaml,
              suite,
              ports,
              settings.credentialVerification(),
              new ForkedServerConfig.Overrides(
                  settings.fernetKey(),
                  settings.database(),
                  settings.searchAlias(),
                  settings.poolSize()));
      return Files.writeString(ForkedJvm.logFile("forked-node-" + number + ".yaml"), yaml);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static Path logPath(int number) {
    return ForkedJvm.logFile("forked-node-" + number + ".log");
  }

  private void awaitReady() {
    try {
      Awaitility.await("forked node " + number + " healthy on admin port " + ports.admin())
          .atMost(READINESS_TIMEOUT)
          .pollInterval(500, MILLISECONDS)
          .failFast("the forked node exited", () -> !process.isAlive())
          .until(this::healthy);
    } catch (ConditionTimeoutException timeout) {
      throw new IllegalStateException(
          "Forked node never became healthy: " + logPath(number), timeout);
    } catch (RuntimeException failure) {
      if (!process.isAlive()) {
        throw new ProcessExitedEarly(failure);
      }
      throw failure;
    }
  }

  private boolean healthy() {
    try {
      return get(adminUrl("/healthcheck")).statusCode() == 200;
    } catch (UncheckedIOException notYet) {
      return false;
    }
  }

  private void requireSameJwks() {
    String own = get(apiBase() + "/api/v1/system/config/jwks").body();
    String suite = get(TestSuiteBootstrap.getBaseUrl() + "/api/v1/system/config/jwks").body();
    if (!own.equals(suite)) {
      throw new IllegalStateException(
          "Forked node publishes different signing keys than the suite");
    }
  }

  private String scrape() {
    return get(adminUrl("/prometheus")).body();
  }

  private String adminUrl(String path) {
    return "http://localhost:" + ports.admin() + path;
  }

  private static HttpResponse<String> get(String url) {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(url)).timeout(SCRAPE_TIMEOUT).GET().build();
    try {
      return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while calling " + url, interrupted);
    }
  }

  private static Ports freePorts() {
    try (ServerSocket http = new ServerSocket(0);
        ServerSocket admin = new ServerSocket(0)) {
      return new Ports(http.getLocalPort(), admin.getLocalPort());
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  /** The process ended while the node was starting; the caller may retry with other ports. */
  private static final class ProcessExitedEarly extends RuntimeException {
    ProcessExitedEarly(Throwable cause) {
      super(cause);
    }
  }
}
