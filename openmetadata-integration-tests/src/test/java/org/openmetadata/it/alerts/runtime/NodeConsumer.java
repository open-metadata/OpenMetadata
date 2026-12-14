package org.openmetadata.it.alerts.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.api.LogTurn;
import org.openmetadata.service.events.consumer.api.TurnResult;

/**
 * The consumer of the two-server tests. It reads one entity type and commits after each event,
 * either its position alone or its position with a row of its own. The event's payload is the
 * fault seam: on the server named by {@code holdOn}, the consumer waits in the event, before its
 * commit, at its gate until the test opens it. It marks on its own connection when it reaches an
 * event and whether its commit went through or was refused.
 */
final class NodeConsumer implements LogConsumer {
  private final ConsumerKey key;
  private final Interest interest;
  private final boolean writesRows;
  private final String server;
  private final Jdbi marks;

  NodeConsumer(Node node, ConsumerKey key) {
    this.key = key;
    this.interest = new Interest.Types(Set.of(node.entityType()), Interest.Authors.ANYONE);
    this.writesRows = node.rowKeys().contains(key);
    this.server = node.server();
    this.marks = node.jdbi();
  }

  /** What a node is: its name, the entity type its consumers read, and its consumers. */
  record Node(
      String server,
      String entityType,
      List<ConsumerKey> rowKeys,
      List<ConsumerKey> positionKeys,
      Jdbi jdbi) {}

  @Override
  public ConsumerKey key() {
    return key;
  }

  @Override
  public Interest interest() {
    return interest;
  }

  @Override
  public TurnResult drain(LogTurn turn) throws LeaseLost {
    boolean stop = turn.shouldStop();
    while (!stop) {
      List<LogEvent> events = turn.read(10);
      int handled = 0;
      while (handled < events.size() && !stop) {
        handle(turn, events.get(handled++));
        stop = turn.shouldStop();
      }
      stop = stop || events.isEmpty();
    }
    return new TurnResult.CaughtUp(Duration.ZERO);
  }

  private void handle(LogTurn turn, LogEvent event) throws LeaseLost {
    NodeTables.mark(marks, key.value(), event.offset(), server, NodeTables.REACHED);
    holdIfAsked(JsonUtils.readTree(event.json()).path("payload"));
    try {
      commit(turn, event.offset());
    } catch (LeaseLost lost) {
      NodeTables.mark(marks, key.value(), event.offset(), server, NodeTables.REFUSED);
      throw lost;
    }
    NodeTables.mark(marks, key.value(), event.offset(), server, NodeTables.COMMITTED);
  }

  private void commit(LogTurn turn, long offset) throws LeaseLost {
    if (writesRows) {
      turn.commit(
          offset,
          tx -> {
            tx.attach(NodeTables.NodeRows.class).insert(key.value(), offset, server);
            return null;
          });
    } else {
      turn.commit(offset);
    }
  }

  private void holdIfAsked(JsonNode payload) {
    if (payload.path("holdOn").asText("").equals(server)) {
      NodeTables.passGate(marks, key.value());
    }
  }
}
