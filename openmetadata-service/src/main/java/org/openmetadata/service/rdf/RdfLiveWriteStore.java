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
package org.openmetadata.service.rdf;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;
import org.openmetadata.service.monitoring.OntologyMetrics;
import org.openmetadata.service.rdf.rebuild.RdfLiveWritePause;
import org.openmetadata.service.rdf.storage.RdfStorageMaintenanceException;
import org.openmetadata.service.rdf.storage.RdfStorageUnsupportedException;

/**
 * Shared, ordered delivery and health state, with exhausted writes retained for reconciliation.
 * Writes are delivered oldest first, except that a due membership write goes before older writes of
 * the ordered lane; see {@link RdfLiveWriteLane#next}.
 */
@Slf4j
public final class RdfLiveWriteStore {
  private static final long MAX_HEALTHY_LAG_MILLIS = Duration.ofSeconds(30).toMillis();
  private static final int MAX_ERROR_LENGTH = 8192;
  private static final int MAX_DELIVERY_ATTEMPTS = 10;
  // Bounds how long one enqueue holds the producer lock while a cascade enqueues its writes
  // (ADR:2026-10-26-the-rdf-graph-projects-the-live-catalog-only).
  private static final int MAX_WRITES_PER_ENQUEUE = 500;
  private static final int LATER_COPY_WINDOW = 100;
  private static final long MAX_REFRESH_RETIRE_AGE_MILLIS = Duration.ofSeconds(60).toMillis();
  private static final String MEMBERSHIP_ONLY =
      "WHERE lane = " + RdfLiveWriteLane.MEMBERSHIP.code() + " ";
  private static final String ANY_LANE = "";
  private static final String WRITER_LOCK =
      "SELECT id FROM rdf_live_write_guard WHERE id = 'drain-v2' FOR UPDATE";
  private static final String RECORD_ENQUEUED =
      "UPDATE rdf_projection_health SET enqueuedWatermark = GREATEST(enqueuedWatermark, ?) "
          + "WHERE id = 'active'";
  private static final String RECORD_COMPACTION =
      "UPDATE rdf_projection_health SET lastCompactedAt = GREATEST(lastCompactedAt, ?) "
          + "WHERE id = 'active'";
  private static final String START_COMPACTION_CLOCK =
      "UPDATE rdf_projection_health SET lastCompactedAt = ? WHERE id = 'active' "
          + "AND lastCompactedAt = 0";
  private static final String RDF_DISABLED_REASON =
      "A server ran with RDF disabled; the changes made through it are not in the graph";
  private static final String LAST_COMPACTION =
      "SELECT lastCompactedAt FROM rdf_projection_health WHERE id = 'active'";

  private final Jdbi jdbi;
  private final Clock clock;
  // Null when storage maintenance is off: nothing promises a compaction then.
  private final Duration compactionDeadline;

  public RdfLiveWriteStore(final Jdbi jdbi, final Clock clock) {
    this(jdbi, clock, null);
  }

  /**
   * @param compactionDeadline how long the serving dataset may go without a maintenance compaction
   *     before the projection reads as degraded, or null when maintenance is off
   */
  public RdfLiveWriteStore(final Jdbi jdbi, final Clock clock, final Duration compactionDeadline) {
    this.jdbi = jdbi;
    this.clock = clock;
    this.compactionDeadline = compactionDeadline;
  }

  /** New payloads must never reach the queue while legacy consumers can still drain it. */
  public void requireCurrentWriter() {
    final boolean ready =
        jdbi.withHandle(
            handle ->
                handle
                    .createQuery("SELECT id FROM rdf_live_write_guard WHERE id = 'drain-v2'")
                    .mapTo(String.class)
                    .findOne()
                    .isPresent());
    if (!ready) {
      throw new IllegalStateException(
          "RDF live-write protocol migration is missing; run database migrations before enabling RDF");
    }
  }

  public void enqueue(final String payload) {
    jdbi.useTransaction(
        TransactionIsolationLevel.READ_COMMITTED, handle -> enqueue(handle, payload));
  }

  /** Enqueues {@code payloads} in order, a bounded number per transaction. */
  public void enqueueAll(final List<String> payloads) {
    for (int start = 0; start < payloads.size(); start += MAX_WRITES_PER_ENQUEUE) {
      final List<String> chunk =
          payloads.subList(start, Math.min(start + MAX_WRITES_PER_ENQUEUE, payloads.size()));
      jdbi.useTransaction(
          TransactionIsolationLevel.READ_COMMITTED, handle -> enqueueChunk(handle, chunk));
    }
  }

  private void enqueueChunk(final Handle handle, final List<String> payloads) {
    lockEnqueue(handle);
    long lastId = 0;
    for (final String payload : payloads) {
      lastId = insert(handle, payload, RdfLiveWriteLane.ofPayload(payload));
    }
    handle.execute(RECORD_ENQUEUED, lastId);
  }

  /** Enqueue last in the caller's transaction so delivery and the metadata change commit together. */
  public void enqueue(final Handle handle, final String payload) {
    if (!handle.isInTransaction()) {
      throw new IllegalStateException("RDF outbox writes require an open metadata transaction");
    }
    lockEnqueue(handle);
    handle.execute(RECORD_ENQUEUED, insert(handle, payload, RdfLiveWriteLane.ofPayload(payload)));
  }

  /**
   * Gives a write made to the serving graph outside this queue the next queue ID, leaving nothing
   * to deliver. Reasoning input captured before the write then no longer passes for current, while
   * servers that predate this method still drain the queue normally.
   */
  public long recordUntrackedWrite() {
    return jdbi.inTransaction(
        TransactionIsolationLevel.READ_COMMITTED,
        handle -> {
          lockEnqueue(handle);
          final long id = insert(handle, "", RdfLiveWriteLane.ORDERED);
          retire(handle, id);
          return id;
        });
  }

  private static void lockEnqueue(final Handle handle) {
    // Serializing these short transactions makes id order also be commit order. This lock is
    // independent of the consumer fence, so a slow Fuseki write cannot stall producers.
    handle
        .createQuery("SELECT id FROM rdf_live_write_guard WHERE id = 'enqueue' FOR UPDATE")
        .mapTo(String.class)
        .one();
  }

  private long insert(final Handle handle, final String payload, final RdfLiveWriteLane lane) {
    return handle
        .createUpdate(
            "INSERT INTO rdf_live_write_queue (payload, createdAt, lane) "
                + "VALUES (:payload, :createdAt, :lane)")
        .bind("payload", payload)
        .bind("createdAt", clock.millis())
        .bind("lane", lane.code())
        .executeAndReturnGeneratedKeys("id")
        .mapTo(Long.class)
        .one();
  }

  /**
   * Highest queue ID below which every write has been applied or dead-lettered. Dead letters count
   * as passed, or no later write could ever count as applied; the degraded health they record is
   * what marks the graph as missing them.
   */
  public long acknowledgedWatermark() {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    "SELECT COALESCE((SELECT MIN(id) FROM rdf_live_write_queue) - 1, "
                        + "enqueuedWatermark) FROM rdf_projection_health WHERE id = 'active'")
                .mapTo(Long.class)
                .one());
  }

  /** Highest queue ID handed out so far, including writes recorded from outside the queue. */
  public long enqueuedWatermark() {
    // Rows enqueued by servers that predate the column are counted from the queue itself.
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    "SELECT GREATEST(enqueuedWatermark, "
                        + "COALESCE((SELECT MAX(id) FROM rdf_live_write_queue), 0)) "
                        + "FROM rdf_projection_health WHERE id = 'active'")
                .mapTo(Long.class)
                .one());
  }

  /**
   * As {@link #processNext(Consumer)}, except that a head write {@code supersededByALaterCopy}
   * accepts is retired without being applied when the same payload is queued again shortly after
   * it and the head is younger than the retirement age cap.
   */
  public boolean processNext(
      final Consumer<String> write, final Predicate<String> supersededByALaterCopy) {
    return jdbi.inTransaction(
        TransactionIsolationLevel.READ_COMMITTED,
        handle -> ownsWriter(handle) && processHead(handle, write, supersededByALaterCopy));
  }

  public boolean processNext(final Consumer<String> write) {
    return processNext(write, payload -> false);
  }

  private static boolean ownsWriter(final Handle handle) {
    return handle
        .createQuery(WRITER_LOCK + " SKIP LOCKED")
        .mapTo(String.class)
        .findOne()
        .isPresent();
  }

  /** Whether {@code entry}'s payload is queued again within the next {@value #LATER_COPY_WINDOW} rows. */
  private static boolean hasLaterCopy(final Handle handle, final Entry entry) {
    return handle
            .createQuery(
                "SELECT COUNT(*) FROM (SELECT payload FROM rdf_live_write_queue WHERE id > :id "
                    + "ORDER BY id LIMIT "
                    + LATER_COPY_WINDOW
                    + ") upcoming WHERE upcoming.payload = :payload")
            .bind("id", entry.id())
            .bind("payload", entry.payload())
            .mapTo(Long.class)
            .one()
        > 0;
  }

  /** Excludes queued writes from the projection read through its replacement during a rebuild. */
  public static void withWriterLock(final Handle handle, final Runnable write) {
    handle.useTransaction(
        TransactionIsolationLevel.READ_COMMITTED,
        transaction -> {
          transaction.createQuery(WRITER_LOCK).mapTo(String.class).one();
          write.run();
        });
  }

  private boolean processHead(
      final Handle handle,
      final Consumer<String> write,
      final Predicate<String> supersededByALaterCopy) {
    final long now = clock.millis();
    final Entry entry = readyHead(handle, now);
    if (entry == null) {
      return false;
    }
    final long ageMillis = Math.max(0, now - entry.createdAt());
    if (ageMillis < MAX_REFRESH_RETIRE_AGE_MILLIS
        && supersededByALaterCopy.test(entry.payload())
        && hasLaterCopy(handle, entry)) {
      retire(handle, entry.id());
      return true;
    }
    OntologyMetrics.recordRdfQueueLag(Duration.ofMillis(ageMillis));
    try {
      write.accept(entry.payload());
    } catch (RuntimeException exception) {
      return recordFailure(handle, entry, exception);
    }
    retire(handle, entry.id());
    return true;
  }

  /**
   * Removes a delivered or dead-lettered row, keeping its ID in the enqueued watermark. Servers that
   * predate the column enqueue without recording it, so the queue row is the only trace of their
   * write until it is retired here. No other code deletes queue rows; see
   * ADR:2026-10-11-rdf-freshness-watermarks-have-one-writer-per-table.
   */
  private static void retire(final Handle handle, final long id) {
    handle.execute("DELETE FROM rdf_live_write_queue WHERE id = ?", id);
    handle.execute(RECORD_ENQUEUED, id);
  }

  private boolean recordFailure(
      final Handle handle, final Entry entry, final RuntimeException failure) {
    final Optional<RdfStorageMaintenanceException> maintenance =
        RdfStorageMaintenanceException.find(failure);
    final int attempts = Math.min(entry.attempts(), Integer.MAX_VALUE - 1) + 1;
    final boolean retired =
        maintenance.isEmpty()
            && (attempts >= MAX_DELIVERY_ATTEMPTS
                || ExceptionUtils.throwableOfType(failure, RdfStorageUnsupportedException.class)
                    != null);
    if (maintenance.isPresent()) {
      deferForMaintenance(handle, entry, maintenance.get());
    } else if (retired) {
      deadLetter(handle, entry, attempts, failure);
    } else {
      handle.execute(
          "UPDATE rdf_live_write_queue SET attempts = ?, nextAttemptAt = ?, lastError = ? WHERE id = ?",
          attempts,
          clock.millis() + retryDelayMillis(attempts),
          failureReason(failure),
          entry.id());
      LOG.warn(
          "Live RDF write {} failed (attempt {}); retained for retry",
          entry.id(),
          attempts,
          failure);
    }
    return retired;
  }

  /** Nothing reached the store, so the write waits for maintenance without using an attempt. */
  private void deferForMaintenance(
      final Handle handle, final Entry entry, final RdfStorageMaintenanceException maintenance) {
    handle.execute(
        "UPDATE rdf_live_write_queue SET nextAttemptAt = ? WHERE id = ?",
        clock.millis() + maintenance.getRetryAfter().toMillis(),
        entry.id());
    LOG.debug("Live RDF write {} waits for storage maintenance", entry.id());
  }

  private void deadLetter(
      final Handle handle, final Entry entry, final int attempts, final RuntimeException failure) {
    final String reason = failureReason(failure);
    markDegraded(handle, reason);
    handle.execute(
        "INSERT INTO rdf_live_write_dead_letter (id, payload, createdAt, attempts, failedAt, lastError, failureVersion) "
            + "SELECT ?, ?, ?, ?, ?, ?, failureVersion FROM rdf_projection_health WHERE id = 'active'",
        entry.id(),
        entry.payload(),
        entry.createdAt(),
        attempts,
        clock.millis(),
        reason);
    retire(handle, entry.id());
    LOG.error(
        "Live RDF write {} failed after {} attempts; dead-lettered for reconciliation",
        entry.id(),
        attempts,
        failure);
  }

  static long retryDelayMillis(final int attempts) {
    return Math.min(60_000, 1000L << Math.min(6, Math.max(0, attempts - 1)));
  }

  static String failureReason(final Throwable failure) {
    final String reason = failure.getClass().getSimpleName() + ": " + failure.getMessage();
    return reason.substring(0, Math.min(reason.length(), MAX_ERROR_LENGTH));
  }

  public long failureVersion() {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery("SELECT failureVersion FROM rdf_projection_health WHERE id = 'active'")
                .mapTo(Long.class)
                .one());
  }

  public void markDegraded(final String reason) {
    jdbi.useHandle(handle -> markDegraded(handle, reason));
  }

  private void markDegraded(final Handle handle, final String reason) {
    final int updated =
        handle.execute(
            "UPDATE rdf_projection_health SET failureVersion = failureVersion + 1, lastError = ?, updatedAt = ? WHERE id = 'active'",
            reason,
            clock.millis());
    if (updated != 1) {
      throw new IllegalStateException("RDF projection health row is missing");
    }
  }

  public void markRebuilt(final long failureVersion) {
    jdbi.useTransaction(
        handle -> {
          handle.execute(
              "UPDATE rdf_projection_health SET repairedVersion = GREATEST(repairedVersion, ?) WHERE id = 'active'",
              failureVersion);
          handle.execute(
              "DELETE FROM rdf_live_write_dead_letter WHERE failureVersion <= ?", failureVersion);
        });
  }

  public boolean isDegraded() {
    return jdbi.withHandle(
        handle -> {
          final boolean unrepaired =
              handle
                  .createQuery(
                      "SELECT failureVersion > repairedVersion FROM rdf_projection_health WHERE id = 'active'")
                  .mapTo(Boolean.class)
                  .one();
          // Writes held back by maintenance are late by design, not failing.
          final boolean lagging =
              Stream.of(MEMBERSHIP_ONLY, ANY_LANE)
                      .flatMap(where -> headAge(handle, where).stream())
                      .anyMatch(this::isLagging)
                  && !RdfLiveWritePause.isPaused(handle, clock.millis());
          return unrepaired || lagging || compactionOverdue(handle);
        });
  }

  /**
   * Records that a server ran with RDF off; written when it starts, when its stop begins and again
   * at the end of its stop. Changes made through it never reach the graph, so the projection is
   * degraded like any other lost write: only a rebuild of the entire projection that starts
   * afterwards repairs it.
   */
  public void recordRdfDisabled() {
    markDegraded(RDF_DISABLED_REASON);
  }

  /** Records that storage maintenance compacted the serving dataset, whichever server ran it. */
  public void recordCompaction() {
    jdbi.useHandle(handle -> handle.execute(RECORD_COMPACTION, clock.millis()));
  }

  /**
   * When storage maintenance last compacted the serving dataset. The first call starts the clock,
   * so a new installation is not overdue before maintenance has had a chance to run.
   */
  public Instant lastCompaction() {
    return jdbi.withHandle(
        handle -> {
          handle.execute(START_COMPACTION_CLOCK, clock.millis());
          return Instant.ofEpochMilli(handle.createQuery(LAST_COMPACTION).mapTo(Long.class).one());
        });
  }

  private boolean compactionOverdue(final Handle handle) {
    final long last =
        compactionDeadline == null
            ? 0
            : handle.createQuery(LAST_COMPACTION).mapTo(Long.class).one();
    return last > 0 && clock.millis() - last > compactionDeadline.toMillis();
  }

  public long pendingWrites() {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery("SELECT COUNT(*) FROM rdf_live_write_queue")
                .mapTo(Long.class)
                .one());
  }

  private boolean isLagging(final HeadAge head) {
    return head.attempts() > 0 || clock.millis() - head.createdAt() >= MAX_HEALTHY_LAG_MILLIS;
  }

  /** The age and attempts of the oldest write, without its payload: graph reads ask for them. */
  private static Optional<HeadAge> headAge(final Handle handle, final String where) {
    return handle
        .createQuery(
            "SELECT createdAt, attempts FROM rdf_live_write_queue " + where + "ORDER BY id LIMIT 1")
        .map(
            (result, context) ->
                new HeadAge(result.getLong("createdAt"), result.getInt("attempts")))
        .findOne();
  }

  private static Entry readyHead(final Handle handle, final long now) {
    return RdfLiveWriteLane.next(
        membershipHead(handle),
        oldest(handle),
        oldestUnknownLaneId(handle),
        Entry::id,
        entry -> entry.nextAttemptAt() <= now);
  }

  private static Entry membershipHead(final Handle handle) {
    return head(handle, MEMBERSHIP_ONLY);
  }

  private static Entry oldest(final Handle handle) {
    return head(handle, ANY_LANE);
  }

  private static Long oldestUnknownLaneId(final Handle handle) {
    // Ordering by lane first lets the (lane, id) index serve this whatever the statistics say.
    return handle
        .createQuery(
            "SELECT id FROM rdf_live_write_queue WHERE lane IS NULL ORDER BY lane, id LIMIT 1")
        .mapTo(Long.class)
        .findOne()
        .orElse(null);
  }

  private static Entry head(final Handle handle, final String where) {
    return handle
        .createQuery(
            "SELECT id, payload, createdAt, attempts, nextAttemptAt FROM rdf_live_write_queue "
                + where
                + "ORDER BY id LIMIT 1")
        .map(
            (result, context) ->
                new Entry(
                    result.getLong("id"),
                    result.getString("payload"),
                    result.getLong("createdAt"),
                    result.getInt("attempts"),
                    result.getLong("nextAttemptAt")))
        .findOne()
        .orElse(null);
  }

  private record Entry(long id, String payload, long createdAt, int attempts, long nextAttemptAt) {}

  private record HeadAge(long createdAt, int attempts) {}
}
