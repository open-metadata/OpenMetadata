package org.openmetadata.it.alerts.runtime;

import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.openmetadata.it.util.ScratchSchema;
import org.openmetadata.service.events.consumer.runtime.port.LogReader;
import org.openmetadata.service.events.consumer.runtime.port.LogReaderContract;
import org.openmetadata.service.events.consumer.runtime.store.JdbiLogReader;

/**
 * The log reader's promises on a copy of the runtime's tables. The copy has no users, so the test
 * stores the bot a people-only read leaves out.
 */
class JdbiLogReaderIT extends LogReaderContract {
  private static final String BOT = "scratch-bot";
  @AutoClose private final ScratchSchema copy = RuntimeScratch.open();
  private final JdbiLogReader log = new JdbiLogReader(copy.jdbi());

  @BeforeEach
  void storeTheBot() {
    RuntimeScratch.storeBot(copy, BOT);
  }

  @Override
  protected LogReader log() {
    return log;
  }

  @Override
  protected long append(String entityType, String author, String json) {
    return RuntimeScratch.append(copy, entityType, author, json);
  }

  @Override
  protected String aBot() {
    return BOT;
  }
}
