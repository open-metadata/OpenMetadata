package org.openmetadata.it.alerts.runtime;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.jdbi.v3.sqlobject.SqlObjects;
import org.openmetadata.service.events.consumer.api.ChangeEventConsumer;
import org.openmetadata.service.events.consumer.api.ConsumerDefinition;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.ConsumerSource;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.events.consumer.runtime.ConsumerRuntime;
import org.openmetadata.service.events.consumer.runtime.MonotonicClock;
import org.openmetadata.service.events.consumer.runtime.RunQueues;
import org.openmetadata.service.events.consumer.runtime.RuntimeSettings;
import org.openmetadata.service.events.consumer.runtime.metrics.MicrometerRuntimeEvents;
import org.openmetadata.service.events.consumer.runtime.store.JdbiClaimStore;
import org.openmetadata.service.events.consumer.runtime.store.JdbiLogReader;
import org.openmetadata.service.events.consumer.runtime.store.JdbiPositionStore;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareAnnotationSqlLocator;

/**
 * One server's change event consumer runtime and nothing else: the production runtime and stores on
 * a connection of their own, running the test consumers. The two-server tests run one in the test
 * JVM and one in a forked JVM, both against the test's copy of the runtime's tables. A node stops
 * as a server does: it says it is stopping, so running turns end at their next check, and then
 * stops its runtime.
 */
final class RuntimeNode {
  private final ConsumerRuntime runtime;
  private final MeterRegistry registry;
  private final AtomicBoolean stopping = new AtomicBoolean();
  private final NodeConsumer.Node node;

  /** How fast the node's runtime turns: short, so a lease runs out within a test. */
  record Timing(Duration lease, Duration renew, Duration turn, Duration scan) {
    static final Timing FAST =
        new Timing(
            Duration.ofSeconds(6),
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofMillis(200));

    Timing withLease(Duration longer, Duration renewal) {
      return new Timing(longer, renewal, turn, scan);
    }
  }

  /** Where a node connects. */
  record Connection(String url, String user, String password) {}

  RuntimeNode(NodeConsumer.Node node, Timing timing) {
    this.node = node;
    this.registry = new SimpleMeterRegistry();
    RuntimeSettings settings = settings(node.server(), timing);
    this.runtime =
        new ConsumerRuntime(
            new ConsumerRuntime.Stores(
                new JdbiClaimStore(node.jdbi(), timing.lease()),
                new JdbiPositionStore(node.jdbi()),
                new JdbiLogReader(node.jdbi())),
            List.of(new NodeSource(node)),
            new ConsumerRuntime.Wiring(
                settings,
                new RunQueues(settings.backlogShare()),
                new MicrometerRuntimeEvents(registry),
                MonotonicClock.system(),
                () -> {},
                stopping::get));
  }

  static Jdbi connect(Connection connection) {
    Jdbi jdbi = Jdbi.create(connection.url(), connection.user(), connection.password());
    jdbi.installPlugin(new SqlObjectPlugin());
    jdbi.getConfig(SqlStatements.class).setUnusedBindingAllowed(true);
    String driver =
        connection.url().startsWith("jdbc:mysql")
            ? "com.mysql.cj.jdbc.Driver"
            : "org.postgresql.Driver";
    jdbi.getConfig(SqlObjects.class).setSqlLocator(new ConnectionAwareAnnotationSqlLocator(driver));
    return jdbi;
  }

  void start() {
    runtime.start();
  }

  void stop() {
    stopping.set(true);
    NodeTables.markStopping(node.jdbi(), node.server());
    try {
      runtime.stop();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  /** How many times this node found a consumer it had work for leased by another server. */
  double skipped(ConsumerKey key) {
    return registry.find("consumer.turns.skipped").tag("consumer", key.value()).counters().stream()
        .mapToDouble(counter -> counter.count())
        .sum();
  }

  private static RuntimeSettings settings(String server, Timing timing) {
    return RuntimeSettings.validated(
        new RuntimeSettings(
            3,
            1,
            timing.turn(),
            timing.scan(),
            timing.lease(),
            timing.renew(),
            4,
            RuntimeSettings.MOST_ROWS_PER_READ,
            RuntimeSettings.MOST_ROWS_PER_READ,
            RuntimeSettings.MOST_BYTES_PER_READ,
            Duration.ofSeconds(2),
            Duration.ofDays(7),
            100_000,
            server));
  }

  /** Lists the node's consumers, each at version 1. */
  private record NodeSource(NodeConsumer.Node node) implements ConsumerSource {
    @Override
    public List<ConsumerDefinition> list() {
      List<ConsumerKey> keys = new ArrayList<>(node.rowKeys());
      keys.addAll(node.positionKeys());
      return keys.stream().map(key -> new ConsumerDefinition(key, "1", Priority.STANDARD)).toList();
    }

    @Override
    public ChangeEventConsumer build(ConsumerDefinition definition) {
      return new NodeConsumer(node, definition.key());
    }
  }
}
