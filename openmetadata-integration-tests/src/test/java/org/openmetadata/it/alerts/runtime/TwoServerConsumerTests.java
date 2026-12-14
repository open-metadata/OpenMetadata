package org.openmetadata.it.alerts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.awaitility.Awaitility;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.alerts.runtime.NodeTables.Mark;
import org.openmetadata.it.alerts.runtime.NodeTables.Row;
import org.openmetadata.it.bootstrap.ForkedProcess;
import org.openmetadata.it.util.ScratchSchema;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.runtime.store.JdbiClaimStore;
import org.openmetadata.service.events.consumer.runtime.store.JdbiPositionStore;

/**
 * Two servers running the same consumers against one copy of the runtime's tables: server A in the
 * test JVM and server B in a forked JVM that the tests stop, kill and freeze. Each test has its own
 * copy, entity type and consumers. A test holds B inside an event with a gate it opens itself, so
 * no outcome depends on how long a pause lasts. Subclasses choose how both servers connect.
 */
abstract class TwoServerConsumerTests {
  private static final String A = "server-a";
  private static final String B = "server-b";
  private static final Duration NODE_START = Duration.ofSeconds(60);
  private static final Duration SETTLE = Duration.ofSeconds(30);

  @AutoClose private final ScratchSchema database = RuntimeScratch.open();
  private final List<RuntimeNode> inProcess = new ArrayList<>();
  private final List<ForkedProcess> forked = new ArrayList<>();
  private final List<NodeTables.Gate> gates = new ArrayList<>();
  private RuntimeNode.Connection connection;
  private Jdbi jdbi;
  private String entityType;
  private ConsumerKey rowKey;
  private ConsumerKey positionKey;

  /** How both servers, and the test's own reads, reach the test's copy; called once per test. */
  abstract RuntimeNode.Connection connect(ScratchSchema copy);

  @BeforeEach
  void freshConsumers() {
    NodeTables.create(database.jdbi());
    connection = connect(database);
    jdbi = RuntimeNode.connect(connection);
    entityType = "node" + UUID.randomUUID().toString().substring(0, 8);
    rowKey = freshKey();
    positionKey = freshKey();
  }

  @AfterEach
  void stopServers() {
    gates.forEach(NodeTables.Gate::open);
    forked.forEach(ForkedProcess::close);
    inProcess.forEach(RuntimeNode::stop);
  }

  @Test
  void aTurnSkipsAConsumerLeasedElsewhere() {
    NodeTables.Gate gate = gate(rowKey);
    ForkedProcess b = startForked(RuntimeNode.Timing.FAST);
    long first = append(Map.of("holdOn", B));
    awaitMark(rowKey, new Mark(first, B, NodeTables.REACHED));
    RuntimeNode a = startInProcess(RuntimeNode.Timing.FAST);
    Awaitility.await("server A to find the consumer leased by B")
        .atMost(SETTLE)
        .until(() -> a.skipped(rowKey) >= 1);
    gate.open();
    awaitRows(rowKey, 1);
    assertEquals(List.of(new Row(first, B)), NodeTables.rows(jdbi(), rowKey.value()));
    assertFalse(reached(rowKey, first, A), "A never ran the consumer while B held it");
    assertTrue(b.isAlive(), "B is still running");
  }

  @Test
  void aCleanStopHandsTheConsumerOverAtOnce() {
    RuntimeNode.Timing longLease =
        RuntimeNode.Timing.FAST.withLease(Duration.ofSeconds(20), Duration.ofSeconds(2));
    NodeTables.Gate gate = gate(rowKey);
    ForkedProcess b = startForked(longLease);
    long first = append(Map.of("holdOn", B));
    long second = append(Map.of());
    awaitMark(rowKey, new Mark(first, B, NodeTables.REACHED));
    startInProcess(longLease);
    CompletableFuture<Boolean> stopped = CompletableFuture.supplyAsync(() -> b.stop(SETTLE));
    awaitStopping(B);
    gate.open();
    assertTrue(stopped.join(), "B stops after its event in progress");
    long stoppedAt = System.currentTimeMillis();
    awaitRows(rowKey, 2);
    assertEquals(
        List.of(new Row(first, B), new Row(second, A)), NodeTables.rows(jdbi(), rowKey.value()));
    long handedOver = NodeTables.firstMarkAt(jdbi(), rowKey.value(), A, NodeTables.REACHED);
    assertTrue(
        handedOver - stoppedAt < 5000,
        "A ran the consumer " + (handedOver - stoppedAt) + " ms after B stopped, lease 20 s");
  }

  @Test
  void aCrashedServersConsumerRunsElsewhereAfterTheLease() {
    gate(rowKey);
    ForkedProcess b = startForked(RuntimeNode.Timing.FAST);
    long first = append(Map.of("holdOn", B));
    long second = append(Map.of());
    awaitMark(rowKey, new Mark(first, B, NodeTables.REACHED));
    startInProcess(RuntimeNode.Timing.FAST);
    b.crash();
    long crashedAt = System.currentTimeMillis();
    awaitRows(rowKey, 2);
    assertEquals(
        List.of(new Row(first, A), new Row(second, A)), NodeTables.rows(jdbi(), rowKey.value()));
    long tookOver = NodeTables.firstMarkAt(jdbi(), rowKey.value(), A, NodeTables.REACHED);
    assertTrue(
        tookOver - crashedAt >= 4000,
        "A waited for B's lease, 6 s renewed every second: " + (tookOver - crashedAt) + " ms");
  }

  @Test
  void aFrozenServerLosesItsConsumerAndItsCommitOnResumeIsRefused() {
    NodeTables.Gate rowGate = gate(rowKey);
    NodeTables.Gate positionGate = gate(positionKey);
    ForkedProcess b = startForked(RuntimeNode.Timing.FAST);
    long first = append(Map.of("holdOn", B));
    long second = append(Map.of());
    awaitMark(rowKey, new Mark(first, B, NodeTables.REACHED));
    awaitMark(positionKey, new Mark(first, B, NodeTables.REACHED));
    b.freeze();
    startInProcess(RuntimeNode.Timing.FAST);
    awaitMark(rowKey, new Mark(second, A, NodeTables.COMMITTED));
    awaitMark(positionKey, new Mark(second, A, NodeTables.COMMITTED));
    b.resume();
    rowGate.open();
    positionGate.open();
    awaitMark(rowKey, new Mark(first, B, NodeTables.REFUSED));
    awaitMark(positionKey, new Mark(first, B, NodeTables.REFUSED));
    assertEquals(
        List.of(new Row(first, A), new Row(second, A)), NodeTables.rows(jdbi(), rowKey.value()));
    assertFalse(committedBy(rowKey, B), "B's row commit was refused");
    assertFalse(committedBy(positionKey, B), "B's position commit was refused");
    JdbiPositionStore positions = new JdbiPositionStore(jdbi());
    assertEquals(second, positions.position(rowKey).orElseThrow(), "the row consumer's position");
    assertEquals(
        second, positions.position(positionKey).orElseThrow(), "the position consumer's position");
  }

  // B holds the event until its lease, as taken, has run out on the database's clock and A has
  // looked for the consumer once more: only B's renewals keep it from A.
  @Test
  void aTurnLongerThanTheLeaseKeepsIt() {
    NodeTables.Gate gate = gate(rowKey);
    startForked(RuntimeNode.Timing.FAST);
    long first = append(Map.of("holdOn", B));
    awaitMark(rowKey, new Mark(first, B, NodeTables.REACHED));
    long leaseAsTaken = RuntimeScratch.leaseUntil(database.jdbi(), rowKey);
    RuntimeNode a = startInProcess(RuntimeNode.Timing.FAST);
    Awaitility.await("the lease B took to run out without its renewals")
        .atMost(SETTLE)
        .pollInterval(Duration.ofMillis(200))
        .until(() -> RuntimeScratch.databaseNow(database.jdbi()) > leaseAsTaken);
    double skippedBefore = a.skipped(rowKey);
    Awaitility.await("server A to find the consumer still leased by B")
        .atMost(SETTLE)
        .until(() -> a.skipped(rowKey) > skippedBefore);
    gate.open();
    awaitRows(rowKey, 1);
    assertEquals(List.of(new Row(first, B)), NodeTables.rows(jdbi(), rowKey.value()));
    assertFalse(reached(rowKey, first, A), "the lease outlived its 6 s through renewals");
    assertTrue(a.skipped(rowKey) >= 1, "A found the consumer and left it to B");
  }

  // B is held in the event for as long as the test likes, so a delete that waited for the turn
  // would never return.
  @Test
  void anAlertDeleteDuringATurnNeitherDeadlocksNorWaits() {
    NodeTables.Gate gate = gate(rowKey);
    ForkedProcess b = startForked(RuntimeNode.Timing.FAST);
    long first = append(Map.of("holdOn", B));
    awaitMark(rowKey, new Mark(first, B, NodeTables.REACHED));
    assertTimeoutPreemptively(
        Duration.ofSeconds(10),
        () -> new JdbiClaimStore(jdbi(), RuntimeNode.Timing.FAST.lease()).delete(rowKey),
        "the delete waited for the turn B holds");
    gate.open();
    awaitMark(rowKey, new Mark(first, B, NodeTables.REFUSED));
    assertTrue(
        NodeTables.rows(jdbi(), rowKey.value()).isEmpty(), "no row after the consumer was deleted");
    assertFalse(b.output().toLowerCase().contains("deadlock"), "no deadlock on server B");
  }

  @Test
  void aConsumerWithWaitingEventsAndNoNewRowRuns() {
    ForkedProcess b = startForked(RuntimeNode.Timing.FAST);
    long first = append(Map.of());
    awaitMark(rowKey, new Mark(first, B, NodeTables.COMMITTED));
    assertTrue(b.stop(SETTLE), "B stops");
    long second = append(Map.of());
    long third = append(Map.of());
    startInProcess(RuntimeNode.Timing.FAST);
    awaitRows(rowKey, 3);
    assertEquals(
        List.of(new Row(first, B), new Row(second, A), new Row(third, A)),
        NodeTables.rows(jdbi(), rowKey.value()));
  }

  private Jdbi jdbi() {
    return jdbi;
  }

  private NodeTables.Gate gate(ConsumerKey key) {
    NodeTables.Gate gate = NodeTables.Gate.closed(database.jdbi(), key.value());
    gates.add(gate);
    return gate;
  }

  private ForkedProcess startForked(RuntimeNode.Timing timing) {
    ForkedProcess process =
        ForkedProcess.start(
            "consumer-node-" + entityType,
            ConsumerNodeMain.class,
            ConsumerNodeMain.properties(connection, node(B, null), timing));
    forked.add(process);
    process.awaitLine(ConsumerNodeMain.READY, NODE_START);
    return process;
  }

  private RuntimeNode startInProcess(RuntimeNode.Timing timing) {
    RuntimeNode node = new RuntimeNode(node(A, jdbi()), timing);
    inProcess.add(node);
    node.start();
    return node;
  }

  private NodeConsumer.Node node(String server, Jdbi jdbi) {
    return new NodeConsumer.Node(server, entityType, List.of(rowKey), List.of(positionKey), jdbi);
  }

  private long append(Map<String, Object> payload) {
    return RuntimeScratch.append(database, entityType, "alice", JsonUtils.pojoToJson(payload));
  }

  private void awaitMark(ConsumerKey key, Mark mark) {
    Awaitility.await(mark + " on " + key.value())
        .atMost(SETTLE)
        .pollInterval(Duration.ofMillis(100))
        .until(() -> NodeTables.marks(jdbi(), key.value()).contains(mark));
  }

  private void awaitStopping(String server) {
    Awaitility.await(server + " to begin stopping")
        .atMost(SETTLE)
        .pollInterval(Duration.ofMillis(100))
        .until(() -> NodeTables.stopping(jdbi(), server));
  }

  private void awaitRows(ConsumerKey key, int count) {
    Awaitility.await(count + " rows of " + key.value())
        .atMost(SETTLE)
        .pollInterval(Duration.ofMillis(100))
        .until(() -> NodeTables.rows(jdbi(), key.value()).size() >= count);
  }

  private boolean reached(ConsumerKey key, long offset, String server) {
    return NodeTables.marks(jdbi(), key.value())
        .contains(new Mark(offset, server, NodeTables.REACHED));
  }

  private boolean committedBy(ConsumerKey key, String server) {
    return NodeTables.marks(jdbi(), key.value()).stream()
        .anyMatch(m -> m.server().equals(server) && m.what().equals(NodeTables.COMMITTED));
  }

  private static ConsumerKey freshKey() {
    return new ConsumerKey("c" + UUID.randomUUID().toString().replace("-", ""));
  }
}
