package org.openmetadata.service.audit;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryTurnTransaction;
import org.openmetadata.service.jdbi3.CollectionDAO;

/**
 * The audit log table in memory: one row per change event, and an insert for an event that has
 * one writes nothing, as the table's key decides. Inserts through a fenced transaction apply with
 * its commit. Only inserts are kept: the queries are SQL the database runs, covered where it runs.
 */
final class InMemoryAuditLog {
  private final Map<String, AuditLogRecord> rows = new LinkedHashMap<>();

  /** The rows, by change event id. */
  synchronized Map<String, AuditLogRecord> rows() {
    return Map.copyOf(rows);
  }

  /** The table as a data access object whose inserts apply at once. */
  CollectionDAO.AuditLogDAO dao() {
    return new Rows(Runnable::run);
  }

  /** The table as the fenced transaction {@code tx} attaches it: inserts apply with its commit. */
  CollectionDAO.AuditLogDAO in(InMemoryTurnTransaction tx) {
    return new Rows(tx::stage);
  }

  private synchronized void store(AuditLogRecord row) {
    rows.putIfAbsent(row.getChangeEventId(), row);
  }

  private synchronized boolean has(String changeEventId) {
    return rows.containsKey(changeEventId);
  }

  private final class Rows implements CollectionDAO.AuditLogDAO {
    private final Consumer<Runnable> writes;
    private final Set<String> pending = new HashSet<>();

    private Rows(Consumer<Runnable> writes) {
      this.writes = writes;
    }

    @Override
    public int insert(AuditLogRecord record) {
      String id = record.getChangeEventId();
      boolean absent = !has(id) && pending.add(id);
      if (absent) {
        writes.accept(() -> store(record));
      }
      return absent ? 1 : 0;
    }

    @Override
    public List<AuditLogRecord> list(
        String condition,
        String orderClause,
        String orderClauseQualified,
        String userName,
        String actorType,
        String serviceName,
        String entityType,
        String entityFQN,
        String entityFqnHash,
        String eventType,
        Long startTs,
        Long endTs,
        String searchTerm,
        Long afterEventTs,
        Long afterId,
        int limit) {
      throw new UnsupportedOperationException("the audit log's queries run on the database");
    }

    @Override
    public int count(
        String condition,
        int countLimit,
        String userName,
        String actorType,
        String serviceName,
        String entityType,
        String entityFQN,
        String entityFqnHash,
        String eventType,
        Long startTs,
        Long endTs,
        String searchTerm) {
      throw new UnsupportedOperationException("the audit log's queries run on the database");
    }

    @Override
    public int deleteInBatches(long cutoffTs, int limit) {
      throw new UnsupportedOperationException("the audit log's retention runs on the database");
    }
  }
}
