package org.openmetadata.service.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.events.consumer.kit.LogConsumerContract;
import org.openmetadata.service.events.consumer.runtime.fake.FakeDatabase;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryClaimStore;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.slf4j.LoggerFactory;

/**
 * The audit log writer on the consumer contract: its rows commit with its position, so events
 * handed out again write no second row, and an event it cannot read is passed without a row.
 *
 * <p>A new row's line goes to the audit trail, the process-wide logger of {@link
 * AuditLogRepository}, so the class listens on that logger for each test and stops after it, on
 * one thread.
 */
// TODO(issue): Give the audit log writer its audit trail instead of the static audit logger
@Execution(ExecutionMode.SAME_THREAD)
class AuditLogWriterTest extends LogConsumerContract {
  private static final int EVENTS = 25;

  private final InMemoryAuditLog log = new InMemoryAuditLog();
  private final AuditLogRepository repository = new AuditLogRepository(log.dao(), name -> false);
  private final Logger trail = (Logger) LoggerFactory.getLogger(AuditLogRepository.class);
  private final ListAppender<ILoggingEvent> trailLines = new ListAppender<>();

  @BeforeEach
  void listenToTheTrail() {
    trailLines.start();
    trail.addAppender(trailLines);
  }

  @AfterEach
  void stopListening() {
    trail.detachAppender(trailLines);
  }

  @Override
  protected LogConsumer newConsumer() {
    return new AuditLogWriter(repository);
  }

  @Override
  protected void registerDaos(InMemoryClaimStore store) {
    store.register(CollectionDAO.AuditLogDAO.class, log::in);
  }

  @Override
  protected void writeEvents(FakeDatabase database) {
    for (int i = 0; i < EVENTS; i++) {
      ChangeEvent event =
          new ChangeEvent()
              .withId(UUID.randomUUID())
              .withEventType(EventType.ENTITY_UPDATED)
              .withEntityType("table")
              .withUserName("alice");
      database.append("table", "entityUpdated", "alice", JsonUtils.pojoToJson(event));
    }
  }

  @Override
  protected int outsideEffects() {
    return 0;
  }

  @Override
  protected Object rows() {
    return log.rows();
  }

  @Test
  void aTurnStoppedAfterAReadThatHandedItEventsAsksForMoreWork() throws Exception {
    assertEquals(
        new TurnResult.MoreWork(Duration.ZERO),
        resultOfATurnStoppedAfterOneRead(newConsumer()),
        "a busy audit log waits in the backlog queue");
  }

  @Test
  void aTurnThatReadsToTheHeadIsCaughtUp() throws Exception {
    assertEquals(
        new TurnResult.CaughtUp(Duration.ZERO),
        resultOfATurnToTheHead(newConsumer()),
        "nothing left to read");
  }

  // The audit log is a record of every change, so it reads past the bots and the types that other
  // consumers leave out.
  @Test
  void aBotsChangeToAnyTypeOfEntityIsAudited() throws Exception {
    database.markBot("ingestion-bot");
    ChangeEvent byBot =
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEventType(EventType.ENTITY_UPDATED)
            .withEntityType("glossaryTerm")
            .withUserName("ingestion-bot");
    database.append("glossaryTerm", "entityUpdated", "ingestion-bot", JsonUtils.pojoToJson(byBot));

    drainOnce(newConsumer());

    assertEquals(
        Optional.of("ingestion-bot"),
        Optional.ofNullable(log.rows().get(byBot.getId().toString()))
            .map(AuditLogRecord::getUserName),
        "the audit row of the bot's change");
  }

  @Test
  void anEventThatIsNotAChangeEventIsPassed() throws Exception {
    database.append("table", "entityUpdated", "alice", "not json");

    List<Long> commits = drainOnce(newConsumer());

    assertEquals(EVENTS + 1L, commits.getLast(), "the position moved past the unreadable event");
  }

  @Test
  void anEventThatIsNotAChangeEventHasNoRow() throws Exception {
    database.append("table", "entityUpdated", "alice", "not json");

    drainOnce(newConsumer());

    assertEquals(EVENTS, log.rows().size(), "rows written, one per readable event");
  }

  // A lineage edge between tables with dots in their quoted names carries such a name.
  @Test
  void anEventWhoseNameDoesNotParseCostsOnlyItsOwnRow() throws Exception {
    ChangeEvent unparsable =
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEventType(EventType.ENTITY_UPDATED)
            .withEntityType("table")
            .withEntityFullyQualifiedName("svc.db.\"special.dot.table")
            .withUserName("alice");
    database.append("table", "entityUpdated", "alice", JsonUtils.pojoToJson(unparsable));

    List<Long> commits = drainOnce(newConsumer());

    assertEquals(EVENTS + 1L, commits.getLast(), "the position moved past the unparsable event");
    assertEquals(EVENTS, log.rows().size(), "a row for every other event");
  }

  @Test
  void eachNewRowIsLoggedOnceWhenItsEventsAreHandedOutAgain() throws Exception {
    LogConsumer writer = newConsumer();

    drainOnce(writer);
    drainOnce(writer);

    assertEquals(EVENTS, trailLines.list.size(), "audit trail lines, one per new row");
  }
}
