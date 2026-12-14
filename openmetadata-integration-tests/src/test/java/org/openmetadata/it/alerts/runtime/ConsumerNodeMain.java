package org.openmetadata.it.alerts.runtime;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.it.bootstrap.ForkedProcess;
import org.openmetadata.service.events.consumer.api.ConsumerKey;

/**
 * The second server of the two-server tests: a JVM that runs only the consumer runtime with the
 * test consumers. It stops its runtime as a server does when it is asked to stop, and prints
 * {@value #READY} once the runtime runs.
 */
public final class ConsumerNodeMain {
  static final String READY = "CONSUMER NODE READY";
  private static final String PREFIX = "consumerNode.";

  private ConsumerNodeMain() {}

  public static void main(String[] args) throws InterruptedException {
    ForkedProcess.followParent();
    Jdbi jdbi =
        RuntimeNode.connect(
            new RuntimeNode.Connection(property("url"), property("user"), property("password")));
    RuntimeNode node =
        new RuntimeNode(
            new NodeConsumer.Node(
                property("server"),
                property("entityType"),
                keys(property("rowKeys")),
                keys(property("positionKeys")),
                jdbi),
            new RuntimeNode.Timing(
                millis("leaseMillis"),
                millis("renewMillis"),
                millis("turnMillis"),
                millis("scanMillis")));
    Runtime.getRuntime().addShutdownHook(new Thread(node::stop, "consumer-node-stop"));
    node.start();
    System.out.println(READY);
    new CountDownLatch(1).await();
  }

  /** The system properties that start a node with these settings. */
  static Map<String, String> properties(
      RuntimeNode.Connection connection, NodeConsumer.Node node, RuntimeNode.Timing timing) {
    return Map.ofEntries(
        Map.entry(PREFIX + "url", connection.url()),
        Map.entry(PREFIX + "user", connection.user()),
        Map.entry(PREFIX + "password", connection.password()),
        Map.entry(PREFIX + "server", node.server()),
        Map.entry(PREFIX + "entityType", node.entityType()),
        Map.entry(PREFIX + "rowKeys", joined(node.rowKeys())),
        Map.entry(PREFIX + "positionKeys", joined(node.positionKeys())),
        Map.entry(PREFIX + "leaseMillis", String.valueOf(timing.lease().toMillis())),
        Map.entry(PREFIX + "renewMillis", String.valueOf(timing.renew().toMillis())),
        Map.entry(PREFIX + "turnMillis", String.valueOf(timing.turn().toMillis())),
        Map.entry(PREFIX + "scanMillis", String.valueOf(timing.scan().toMillis())));
  }

  private static String joined(List<ConsumerKey> keys) {
    return String.join(",", keys.stream().map(ConsumerKey::value).toList());
  }

  private static List<ConsumerKey> keys(String joined) {
    return Arrays.stream(joined.split(","))
        .filter(s -> !s.isBlank())
        .map(ConsumerKey::new)
        .toList();
  }

  private static Duration millis(String name) {
    return Duration.ofMillis(Long.parseLong(property(name)));
  }

  private static String property(String name) {
    return System.getProperty(PREFIX + name);
  }
}
