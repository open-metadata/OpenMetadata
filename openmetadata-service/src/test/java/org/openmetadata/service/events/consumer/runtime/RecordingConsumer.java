package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.openmetadata.service.events.consumer.api.ConsumerFailure;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.api.LogTurn;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.events.consumer.api.TurnTransaction;

/** A log consumer that keeps every event it handled and commits after each batch. */
final class RecordingConsumer implements LogConsumer {
  final List<Long> handled = new CopyOnWriteArrayList<>();
  final List<Long> setAside = new CopyOnWriteArrayList<>();
  final List<Integer> batchSizes = new CopyOnWriteArrayList<>();
  private final ConsumerKey key;
  private final Interest interest;
  private final Priority priority;
  volatile long failAt = -1;
  volatile TurnResult result = null;
  volatile Consumer<LogTurn> duringTurn = turn -> {};

  RecordingConsumer(String key, Interest interest, Priority priority) {
    this.key = new ConsumerKey(key);
    this.interest = interest;
    this.priority = priority;
  }

  @Override
  public ConsumerKey key() {
    return key;
  }

  @Override
  public Priority priority() {
    return priority;
  }

  @Override
  public Interest interest() {
    return interest;
  }

  @Override
  public TurnResult drain(LogTurn turn) throws ConsumerFailure, LeaseLost {
    duringTurn.accept(turn);
    List<LogEvent> batch = turn.read(100);
    while (!batch.isEmpty() && !turn.shouldStop()) {
      batchSizes.add(batch.size());
      handle(batch);
      turn.commit(batch.getLast().offset());
      batch = turn.read(100);
    }
    return result != null ? result : new TurnResult.CaughtUp(Duration.ZERO);
  }

  private void handle(List<LogEvent> batch) throws ConsumerFailure {
    List<Long> offsets = new ArrayList<>();
    for (LogEvent event : batch) {
      if (event.offset() == failAt) {
        throw new ConsumerFailure("cannot handle " + event.offset(), null);
      }
      offsets.add(event.offset());
    }
    handled.addAll(offsets);
  }

  @Override
  public void setAside(LogEvent event, TurnTransaction tx) {
    setAside.add(event.offset());
  }
}
