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

package org.openmetadata.service.apps.bundles.searchIndex.distributed;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * The distributed reindex jobs this server is running right now, and when each last made progress.
 *
 * <p>The orphan sweep judges a job by its {@code updatedAt} and its reindex lock, both written to
 * the database. A saturated database can stall those writes while the job keeps indexing on this
 * server, and the sweep then failed a live job as abandoned. This registry lets the sweep on the
 * server that runs a job see that it is still alive. See
 * ADR:2026-11-18-the-reindex-orphan-sweep-fails-a-job-only-under-its-lock-and-unchanged.
 *
 * <p>Holds one entry per job this server is running; each run removes its own entry when it ends.
 */
public final class LocalReindexRegistry {

  /** Whether this server coordinates the job or only processes some of its partitions. */
  public enum Role {
    COORDINATOR,
    PARTICIPANT
  }

  /** What the sweep needs to know about a job running on this server. */
  public record Activity(Role role, boolean ownerAlive, long lastProgressAt) {}

  /**
   * How long a job may make no progress before nothing on this server vouches for it any more: the
   * sweep here stops counting its local activity, and its coordinator stops renewing its lock and
   * heartbeat. A run that is wedged, or whose workers have all gone, then blocks new runs for this
   * long plus the ten minutes the sweep waits on a stale heartbeat.
   */
  public static final long PROGRESS_STALL_MS = TimeUnit.MINUTES.toMillis(30);

  private static final ConcurrentMap<UUID, Entry> RUNNING = new ConcurrentHashMap<>();

  private static final long NEVER = Long.MIN_VALUE;

  private LocalReindexRegistry() {}

  /**
   * Records that the calling thread runs {@code jobId} on this server until the returned
   * registration is closed. Registering counts as progress.
   */
  public static Registration register(UUID jobId, Role role) {
    Entry entry = new Entry(role, Thread.currentThread(), System.currentTimeMillis());
    RUNNING.put(jobId, entry);
    return new Registration(jobId, entry);
  }

  /** Notes that {@code jobId} just did work on this server. A no-op for jobs not running here. */
  public static void recordProgress(UUID jobId) {
    recordProgressAt(jobId, System.currentTimeMillis());
  }

  static void recordProgressAt(UUID jobId, long timestamp) {
    Entry entry = jobId != null ? RUNNING.get(jobId) : null;
    if (entry != null) {
      entry.lastProgressAt = timestamp;
    }
  }

  /**
   * Adds threads whose stacks explain a stalled job: the ones that renew its lock and heartbeats.
   */
  public static void watchHeartbeatThreads(UUID jobId, Thread... threads) {
    Entry entry = RUNNING.get(jobId);
    if (entry != null) {
      Arrays.stream(threads).filter(t -> t != null).forEach(entry.heartbeatThreads::add);
    }
  }

  /** The jobs this server is running right now, by role; a copy, safe to iterate. */
  public static Map<UUID, Role> runningJobs() {
    return RUNNING.entrySet().stream()
        .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> entry.getValue().role));
  }

  public static Optional<Activity> activity(UUID jobId) {
    Entry entry = RUNNING.get(jobId);
    return entry == null
        ? Optional.empty()
        : Optional.of(new Activity(entry.role, entry.owner.isAlive(), entry.lastProgressAt));
  }

  /**
   * Returns true for at most one caller per {@code intervalMs} for the given job, so a stall
   * observed by a sweep every two minutes is reported without flooding the log.
   */
  static boolean claimStallWarning(UUID jobId, long now, long intervalMs) {
    final Entry entry = RUNNING.get(jobId);
    return entry != null && entry.claimStallWarning(now, intervalMs);
  }

  /** Current stacks of the job's watched heartbeat threads, for the stall warning. */
  static String describeHeartbeatThreads(UUID jobId, int maxFrames) {
    final Entry entry = RUNNING.get(jobId);
    return entry == null || entry.heartbeatThreads.isEmpty()
        ? "  (no heartbeat threads registered)"
        : entry.heartbeatThreads.stream()
            .map(thread -> describe(thread, maxFrames))
            .collect(Collectors.joining("\n"));
  }

  private static String describe(Thread thread, int maxFrames) {
    String frames =
        Arrays.stream(thread.getStackTrace())
            .limit(maxFrames)
            .map(frame -> "      at " + frame)
            .collect(Collectors.joining("\n"));
    return String.format("  %s (%s)%n%s", thread.getName(), thread.getState(), frames);
  }

  /** Ends a run's registration; closing it twice, or after a newer run registered, is a no-op. */
  public static final class Registration implements AutoCloseable {
    private final UUID jobId;
    private final Entry entry;

    private Registration(UUID jobId, Entry entry) {
      this.jobId = jobId;
      this.entry = entry;
    }

    @Override
    public void close() {
      RUNNING.remove(jobId, entry);
    }
  }

  private static final class Entry {
    private final Role role;
    private final Thread owner;
    private final List<Thread> heartbeatThreads = new CopyOnWriteArrayList<>();
    private volatile long lastProgressAt;
    private long lastStallWarnAt = NEVER;

    /** Whether a stall warning is due now; claiming it starts the next interval. */
    synchronized boolean claimStallWarning(long now, long intervalMs) {
      final boolean due = lastStallWarnAt == NEVER || now - lastStallWarnAt >= intervalMs;
      if (due) {
        lastStallWarnAt = now;
      }
      return due;
    }

    private Entry(Role role, Thread owner, long registeredAt) {
      this.role = role;
      this.owner = owner;
      this.lastProgressAt = registeredAt;
    }
  }
}
