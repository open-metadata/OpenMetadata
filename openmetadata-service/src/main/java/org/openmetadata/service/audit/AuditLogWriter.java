/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.audit;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.api.LogTurn;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.events.consumer.api.TurnTransaction;
import org.openmetadata.service.jdbi3.CollectionDAO;

/**
 * Writes every change event, by anyone, to the audit log. A batch's rows commit in the transaction
 * that moves the position past it, so each event's row is written once however often a turn
 * repeats. Gaps in the offsets are the runtime's to wait out. An event that cannot be read as a
 * change event is logged and passed.
 */
@Slf4j
public final class AuditLogWriter implements LogConsumer {
  public static final ConsumerKey KEY = new ConsumerKey("system.auditLog");
  static final int BATCH_SIZE = 100;

  private final AuditLogRepository repository;

  public AuditLogWriter(AuditLogRepository repository) {
    this.repository = repository;
  }

  @Override
  public ConsumerKey key() {
    return KEY;
  }

  @Override
  public Priority priority() {
    return Priority.SYSTEM;
  }

  @Override
  public Interest interest() {
    return Interest.allTypes();
  }

  // A turn that stops after a read that handed it events may have left work behind: it says so,
  // and the runtime puts it in the backlog queue.
  @Override
  public TurnResult drain(LogTurn turn) throws LeaseLost {
    TurnResult result = new TurnResult.CaughtUp(Duration.ZERO);
    boolean stop = turn.shouldStop();
    while (!stop) {
      List<LogEvent> events = turn.read(BATCH_SIZE);
      if (!events.isEmpty()) {
        List<AuditLogRecord> rows = rowsOf(events);
        List<AuditLogRecord> written =
            turn.commit(events.getLast().offset(), tx -> insert(tx, rows));
        written.forEach(repository::logAuditTrail);
      }
      result =
          events.isEmpty()
              ? new TurnResult.CaughtUp(Duration.ZERO)
              : new TurnResult.MoreWork(Duration.ZERO);
      stop = events.isEmpty() || turn.shouldStop();
    }
    return result;
  }

  /** An event set aside after repeated failures has no row; the log says so. */
  @Override
  public void setAside(LogEvent event, TurnTransaction tx) {
    LOG.error(
        "Audit log set aside change event at offset {} after repeated failures; it has no audit row",
        event.offset());
  }

  private List<AuditLogRecord> rowsOf(List<LogEvent> events) {
    List<AuditLogRecord> rows = new ArrayList<>();
    for (LogEvent event : events) {
      changeOf(event).flatMap(change -> recordOf(event, change)).ifPresent(rows::add);
    }
    return rows;
  }

  // An event whose row cannot be built, such as one whose name does not parse, costs its own row
  // only: failing the turn would hold every later event behind it until it is set aside.
  private Optional<AuditLogRecord> recordOf(LogEvent event, ChangeEvent change) {
    Optional<AuditLogRecord> row = Optional.empty();
    try {
      row = repository.recordOf(change);
    } catch (RuntimeException unbuildable) {
      LOG.error(
          "Audit log skipped change event at offset {}: its audit row could not be built",
          event.offset(),
          unbuildable);
    }
    return row;
  }

  private static List<AuditLogRecord> insert(TurnTransaction tx, List<AuditLogRecord> rows) {
    CollectionDAO.AuditLogDAO dao = tx.attach(CollectionDAO.AuditLogDAO.class);
    return rows.stream().filter(row -> AuditLogRepository.insert(dao, row)).toList();
  }

  private static Optional<ChangeEvent> changeOf(LogEvent event) {
    Optional<ChangeEvent> change = Optional.empty();
    try {
      change = Optional.of(JsonUtils.readValue(event.json(), ChangeEvent.class));
    } catch (RuntimeException unreadable) {
      LOG.error(
          "Audit log skipped change event at offset {}: it is not a readable change event",
          event.offset(),
          unreadable);
    }
    return change;
  }
}
