package org.openmetadata.service.governance.workflows.trigger;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.kit.LogConsumerContract;
import org.openmetadata.service.events.consumer.runtime.fake.FakeDatabase;

/**
 * The workflow dispatcher keeps the log consumer contract: its starts are its effects outside the
 * database, and its pending starts the rows it writes with its position.
 */
class WorkflowDispatcherContractTest extends LogConsumerContract {
  private final DispatcherFakes fakes = new DispatcherFakes();

  @Override
  protected LogConsumer newConsumer() {
    fakes.definitions.set(
        List.of(TriggerIndexTest.eventBased("Reviews", Entity.GLOSSARY_TERM, Set.of())));
    return fakes.dispatcher();
  }

  @Override
  protected void writeEvents(FakeDatabase database) {
    UUID failing = UUID.randomUUID();
    fakes.failingEntities.add(failing);
    for (int i = 0; i < 12; i++) {
      UUID term = i % 4 == 0 ? failing : UUID.randomUUID();
      database.append(
          Entity.GLOSSARY_TERM,
          "entityCreated",
          "alice",
          DispatcherFakes.termEvent(term, EventType.ENTITY_CREATED, "alice"));
      database.append("table", "entityCreated", "alice", "{}");
    }
  }

  @Override
  protected int outsideEffects() {
    return fakes.starts.size();
  }

  @Override
  protected Object rows() {
    return fakes.pendingRows.stream().map(row -> row.start().runId()).sorted().toList();
  }
}
