package org.openmetadata.service.events.consumer.runtime.port;

import org.openmetadata.service.events.consumer.runtime.fake.FakeDatabase;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryLogReader;

class InMemoryLogReaderTest extends LogReaderContract {
  private final FakeDatabase database = new FakeDatabase();
  private final InMemoryLogReader log = new InMemoryLogReader(database);

  @Override
  protected LogReader log() {
    return log;
  }

  @Override
  protected long append(String entityType, String author, String json) {
    return database.append(entityType, "entityUpdated", author, json);
  }

  @Override
  protected String aBot() {
    database.markBot("ingestion-bot");
    return "ingestion-bot";
  }
}
