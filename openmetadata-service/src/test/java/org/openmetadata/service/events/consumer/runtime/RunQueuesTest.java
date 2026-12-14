package org.openmetadata.service.events.consumer.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.Interest.Authors;
import org.openmetadata.service.events.consumer.api.Priority;

class RunQueuesTest {
  private final RunQueues queues = new RunQueues(4);

  @Test
  void freshGoesAheadOfBacklogExceptOnePickInFour() throws InterruptedException {
    queue(RunQueues.Queue.BACKLOG, "b1", "b2", "b3");
    queue(RunQueues.Queue.FRESH, "f1", "f2", "f3", "f4", "f5", "f6");

    assertEquals(List.of("f1", "f2", "f3", "b1", "f4", "f5", "f6", "b2", "b3"), drain(false));
  }

  @Test
  void eachQueueIsFirstInFirstOut() throws InterruptedException {
    queues.add(slot("b1", Priority.STANDARD), RunQueues.Queue.BACKLOG);
    queues.add(slot("b2", Priority.STANDARD), RunQueues.Queue.BACKLOG);
    assertEquals(List.of("b1", "b2"), drain(false));
  }

  @Test
  void theReservedWorkerTakesOnlySystemConsumers() throws InterruptedException {
    queues.add(slot("alert", Priority.STANDARD), RunQueues.Queue.FRESH);
    queues.add(slot("audit", Priority.SYSTEM), RunQueues.Queue.BACKLOG);
    assertEquals(List.of("audit"), drain(true));
    assertEquals(List.of("alert"), drain(false));
  }

  @Test
  void aWorkerTakesNothingFromEmptyQueues() throws InterruptedException {
    assertEquals(Optional.empty(), queues.take(false, Duration.ZERO));
  }

  private List<String> drain(boolean systemOnly) throws InterruptedException {
    List<String> order = new ArrayList<>();
    for (Optional<RunQueues.Pick> pick = queues.take(systemOnly, Duration.ZERO);
        pick.isPresent();
        pick = queues.take(systemOnly, Duration.ZERO)) {
      order.add(pick.get().slot().key().value());
    }
    return order;
  }

  private static ConsumerSlot slot(String name, Priority priority) {
    return new ConsumerSlot(
        new RecordingConsumer(name, new Interest.Types(Set.of("table"), Authors.ANYONE), priority));
  }

  private void queue(RunQueues.Queue queue, String... names) {
    List.of(names).forEach(name -> queues.add(slot(name, Priority.STANDARD), queue));
  }
}
