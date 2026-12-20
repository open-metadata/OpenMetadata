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
import java.util.OptionalLong;
import java.util.function.Consumer;
import java.util.function.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;
import org.openmetadata.service.monitoring.OntologyMetrics;
import org.openmetadata.service.rdf.rebuild.RdfLiveWritePause;
import org.openmetadata.service.rdf.storage.RdfStorageMaintenanceException;
import org.openmetadata.service.rdf.storage.RdfStorageUnsupportedException;

/** Shared, ordered delivery and health state, with exhausted writes retained for reconciliation. */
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
  private static final String WRITER_LOCK =
      "SELECT id FROM rdf_live_write_guard WHERE id = 'drain-v2' FOR UPDATE";
  private static final String RECORD_ENQUEUED =
      "UPDATE rdf_projection_health SET enqueuedWatermark = GREATEST(enqueuedWatermark, ?) "
          + "WHERE id = 'active'";
  private static final long STORE_UNAVAILABLE_RETRY_MILLIS = Duration.ofSeconds(10).toMillis();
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
      lastId = insert(handle, payload);
    }
    handle.execute(RECORD_ENQUEUED, lastId);
  }

  /** Enqueue last in the caller's transaction so delivery and the metadata change commit together. */
  public void enqueue(final Handle handle, final String payload) {
    if (!handle.isInTransaction()) {
      throw new IllegalStateException("RDF outbox writes require an open metadata transaction");
    }
    lockEnqueue(handle);
    handle.execute(RECORD_ENQUEUED, insert(handle, payload));
  }

  /**
   * Gives a write made to the serving graph outside this queue the next queue ID, leaving nothing
   * to deliver. Reasoning input captured before the write then no longer passes for current, while
   * servers that predate this method still drain the queue normally.
   */
  public long recordUntrackedWrite() {
    return jdbi.inTransaction(TransactionIsolationLevel.READ_COMMITTED, this::recordUntrackedWrite);
  }

  private long recordUntrackedWrite(final Handle handle) {
    lockEnqueue(handle);
    final long id = insert(handle, "");
    retire(handle, id);
    return id;
  }

  private static void lockEnqueue(final Handle handle) {
    // Serializing these short transactions makes id order also be commit order. This lock is
    // independent of the consumer fence, so a slow Fuseki write cannot stall producers.
    handle
        .createQuery("SELECT id FROM rdf_live_write_guard WHERE id = 'enqueue' FOR UPDATE")
        .mapTo(String.class)
        .one();
  }

  private long insert(final Handle handle, final String payload) {
    return handle
        .createUpdate(
            "INSERT INTO rdf_live_write_queue (payload, createdAt) VALUES (:payload, :createdAt)")
        .bind("payload", payload)
        .bind("createdAt", clock.millis())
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
    final Entry entry = head(handle);
    final long now = clock.millis();
    if (entry == null || entry.nextAttemptAt() > now) {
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
    final boolean storeUnavailable =
        maintenance.isEmpty() && failure instanceof RdfStoreUnavailableException;
    final int attempts = Math.min(entry.attempts(), Integer.MAX_VALUE - 1) + 1;
    final boolean retired =
        maintenance.isEmpty()
            && !storeUnavailable
            && (attempts >= MAX_DELIVERY_ATTEMPTS
                || ExceptionUtils.throwableOfType(failure, RdfStorageUnsupportedException.class)
                    != null);
    if (maintenance.isPresent()) {
      deferForMaintenance(handle, entry, maintenance.get());
    } else if (storeUnavailable) {
      waitForStore(handle, entry, failure);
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

  /** An unreachable store says nothing about this write, so it waits without spending an attempt. */
  private void waitForStore(
      final Handle handle, final Entry entry, final RuntimeException failure) {
    handle.execute(
        "UPDATE rdf_live_write_queue SET nextAttemptAt = ?, lastError = ? WHERE id = ?",
        clock.millis() + STORE_UNAVAILABLE_RETRY_MILLIS,
        failureReason(failure),
        entry.id());
    LOG.warn("RDF store unreachable; live write {} waits for it", entry.id());
  }

  /**
   * Replays up to {@code limit} dead letters, oldest first, through {@code replay}. A replayed
   * letter is kept until every failure since the last repair has been replayed; health then clears
   * and those letters go. A failure that left no dead letter keeps the projection degraded until a
   * rebuild.
   *
   * @return how many letters replayed successfully
   */
  public int replayDeadLetters(final int limit, final Consumer<String> replay) {
    return jdbi.inTransaction(
        TransactionIsolationLevel.READ_COMMITTED,
        handle -> ownsWriter(handle) ? replayDeadLetters(handle, limit, replay) : 0);
  }

  public boolean hasDeadLettersToReplay() {
    return jdbi.withHandle(
        handle ->
            handle
                    .createQuery(
                        "SELECT COUNT(*) FROM rdf_live_write_dead_letter WHERE replayedAt IS NULL")
                    .mapTo(Long.class)
                    .one()
                > 0);
  }

  private int replayDeadLetters(
      final Handle handle, final int limit, final Consumer<String> replay) {
    int replayed = 0;
    for (final DeadLetter letter : deadLettersToReplay(handle, limit)) {
      replayed += replayDeadLetter(handle, letter, replay) ? 1 : 0;
    }
    if (replayed > 0) {
      // Replays write the serving graph outside the queue, so reasoning read before them is stale.
      // Recorded with the replay itself: a server stopping in between would leave it passing for
      // current for good. Taken before the health row, in the order producers lock the two.
      recordUntrackedWrite(handle);
    }
    clearHealthIfEveryFailureWasReplayed(handle);
    return replayed;
  }

  private boolean replayDeadLetter(
      final Handle handle, final DeadLetter letter, final Consumer<String> replay) {
    boolean replayed = true;
    try {
      replay.accept(letter.payload());
      handle.execute(
          "UPDATE rdf_live_write_dead_letter SET replayedAt = ? WHERE id = ?",
          clock.millis(),
          letter.id());
    } catch (RuntimeException failure) {
      replayed = false;
      handle.execute(
          "UPDATE rdf_live_write_dead_letter SET attempts = attempts + 1, failedAt = ?, lastError = ? WHERE id = ?",
          clock.millis(),
          failureReason(failure),
          letter.id());
      LOG.warn(
          "Replaying dead-lettered RDF write {} failed; kept for the next replay", letter.id());
    }
    return replayed;
  }

  /** Each failure bumps the version by one, so replayed letters must cover the whole gap. */
  private void clearHealthIfEveryFailureWasReplayed(final Handle handle) {
    final HealthVersions health = healthVersions(handle, " FOR UPDATE");
    if (health.unrepaired() > 0
        && replayedFailureVersions(handle, health) == health.unrepaired()
        && unreplayedDeadLetters(handle, health) == 0) {
      handle.execute(
          "UPDATE rdf_projection_health SET repairedVersion = ? WHERE id = 'active'",
          health.failureVersion());
      handle.execute(
          "DELETE FROM rdf_live_write_dead_letter WHERE failureVersion <= ? AND replayedAt IS NOT NULL",
          health.failureVersion());
      LOG.info("Every RDF projection failure was replayed; projection is healthy again");
    }
  }

  /**
   * Whether the graph misses something that replaying dead letters cannot restore, so only a full
   * rebuild repairs it: a failure that left no dead letter, as when a server ran with RDF off, or a
   * dead letter that still fails {@code replayWindow} after it was queued.
   */
  public boolean needsRebuild(final Duration replayWindow) {
    return jdbi.withHandle(
        handle -> {
          final HealthVersions health = healthVersions(handle, "");
          final long queuedBefore = clock.millis() - replayWindow.toMillis();
          return health.unrepaired() > 0
              && (countDeadLetters(handle, "COUNT(DISTINCT failureVersion)", "1 = 1", health)
                      < health.unrepaired()
                  || countDeadLetters(
                          handle,
                          "COUNT(*)",
                          "replayedAt IS NULL AND createdAt <= " + queuedBefore,
                          health)
                      > 0);
        });
  }

  private static HealthVersions healthVersions(final Handle handle, final String lock) {
    return handle
        .createQuery(
            "SELECT failureVersion, repairedVersion FROM rdf_projection_health WHERE id = 'active'"
                + lock)
        .map(
            (result, context) ->
                new HealthVersions(
                    result.getLong("failureVersion"), result.getLong("repairedVersion")))
        .one();
  }

  private static long replayedFailureVersions(final Handle handle, final HealthVersions health) {
    return countDeadLetters(
        handle, "COUNT(DISTINCT failureVersion)", "replayedAt IS NOT NULL", health);
  }

  private static long unreplayedDeadLetters(final Handle handle, final HealthVersions health) {
    return countDeadLetters(handle, "COUNT(*)", "replayedAt IS NULL", health);
  }

  private static long countDeadLetters(
      final Handle handle,
      final String aggregate,
      final String replayState,
      final HealthVersions health) {
    return handle
        .createQuery(
            "SELECT "
                + aggregate
                + " FROM rdf_live_write_dead_letter WHERE failureVersion > ? AND failureVersion <= ? AND "
                + replayState)
        .bind(0, health.repairedVersion())
        .bind(1, health.failureVersion())
        .mapTo(Long.class)
        .one();
  }

  private static List<DeadLetter> deadLettersToReplay(final Handle handle, final int limit) {
    return handle
        .createQuery(
            "SELECT id, payload FROM rdf_live_write_dead_letter WHERE replayedAt IS NULL ORDER BY id LIMIT ?")
        .bind(0, limit)
        .map((result, context) -> new DeadLetter(result.getLong("id"), result.getString("payload")))
        .list();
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
        handle -> isUnrepaired(handle) || isStalled(handle) || compactionOverdue(handle));
  }

  private static boolean isUnrepaired(final Handle handle) {
    return handle
        .createQuery(
            "SELECT failureVersion > repairedVersion FROM rdf_projection_health WHERE id = 'active'")
        .mapTo(Boolean.class)
        .one();
  }

  private static QueueHead queueHead(final Handle handle) {
    return handle
        .createQuery("SELECT createdAt, lastError FROM rdf_live_write_queue ORDER BY id LIMIT 1")
        .map(
            (result, context) ->
                new QueueHead(result.getLong("createdAt"), result.getString("lastError") != null))
        .findOne()
        .orElse(null);
  }

  /**
   * The oldest write has failed, including one that waits out an outage without spending an
   * attempt, or has waited too long. Writes held back by maintenance are late by design, not
   * failing.
   */
  private boolean isStalled(final Handle handle) {
    final QueueHead head = queueHead(handle);
    return head != null
        && (head.failed() || clock.millis() - head.createdAt() >= MAX_HEALTHY_LAG_MILLIS)
        && !RdfLiveWritePause.isPaused(handle, clock.millis());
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

  /** When the oldest write still queued was queued; empty when the queue is drained. */
  public OptionalLong oldestPendingWriteAt() {
    return jdbi.withHandle(
        handle -> {
          final QueueHead head = queueHead(handle);
          return head == null ? OptionalLong.empty() : OptionalLong.of(head.createdAt());
        });
  }

  public long pendingWrites() {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery("SELECT COUNT(*) FROM rdf_live_write_queue")
                .mapTo(Long.class)
                .one());
  }

  private static Entry head(final Handle handle) {
    return handle
        .createQuery(
            "SELECT id, payload, createdAt, attempts, nextAttemptAt FROM rdf_live_write_queue ORDER BY id LIMIT 1")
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

  private record QueueHead(long createdAt, boolean failed) {}

  private record DeadLetter(long id, String payload) {}

  private record HealthVersions(long failureVersion, long repairedVersion) {
    long unrepaired() {
      return failureVersion - repairedVersion;
    }
  }
}
