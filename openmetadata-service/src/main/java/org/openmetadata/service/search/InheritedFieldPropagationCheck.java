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

package org.openmetadata.service.search;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.service.search.EntityManagementClient.ChildUpdateStatus;

/**
 * Inherited fields reach a parent's children through a background update-by-query, so the request
 * that changed the parent has returned before the engine runs it. The engine can still fail that
 * task, for example when its open scroll contexts are exhausted under concurrent update- and
 * delete-by-query load, or finish it having skipped the children a concurrent write changed after
 * the task read them (it proceeds past version conflicts), and nothing would notice: the submission
 * succeeded, so no retry was queued, and those children keep the old value until the next reindex.
 * This reads the status of the tasks of each propagation until they finish and, when one failed or
 * skipped children, queues the parent in the search retry queue with the change being propagated;
 * the retry worker replays that propagation
 * (ADR:2026-11-03-a-failed-background-propagation-is-replayed).
 */
@Slf4j
final class InheritedFieldPropagationCheck {
  static final Duration FIRST_CHECK = Duration.ofSeconds(1);
  static final Duration LONGEST_CHECK_INTERVAL = Duration.ofSeconds(10);
  static final Duration DEADLINE = Duration.ofMinutes(15);
  static final int MAX_REPAIRS_PER_CHANGE = 3;
  static final Duration REPAIR_WINDOW = Duration.ofHours(1);
  static final int MAX_WATCHED_PROPAGATIONS = 1_000;
  static final String INCOMPLETE_METRIC = "search.propagation.incomplete";
  static final String CAPPED_METRIC = "search.propagation.capped";
  private static final ScheduledExecutorService CHECKER =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().name("search-propagation-check").daemon().factory());

  @FunctionalInterface
  interface Scheduler {
    void schedule(Runnable check, Duration delay);
  }

  @FunctionalInterface
  interface StatusReader {
    ChildUpdateStatus read(String taskId) throws IOException;
  }

  @FunctionalInterface
  interface Repair {
    void queue(EntityInterface<?> parent, ChangeDescription change, String reason);
  }

  /** When the parent was last changed, read from the database; null once it is gone. */
  @FunctionalInterface
  interface LastChange {
    Long of(EntityInterface<?> parent);
  }

  /** How a propagation came to run: from the parent's change, or as a replay of it. */
  enum Origin {
    CHANGE,
    REPLAY
  }

  /** One change of a parent; its repairs are counted together whichever task reported them. */
  private record ChangeKey(UUID parentId, Double previousVersion) {}

  private record Watch(
      Set<String> running,
      List<ChildUpdateStatus> finished,
      EntityInterface<?> parent,
      ChangeDescription change,
      Origin origin,
      Duration waited) {}

  private final Scheduler scheduler;
  private final StatusReader statusReader;
  private final Repair repair;
  private final LastChange lastChange;
  private final Ticker ticker;
  private final MeterRegistry meters;
  private final AtomicInteger watched = new AtomicInteger();
  private final AtomicLong unchecked = new AtomicLong();
  // A replay is itself checked; under sustained engine pressure or concurrent child writes it can
  // be incomplete again, and every queue entry restarts the retry worker's attempt count, so the
  // repairs of one change are capped within a window, after which one deferred replay is scheduled.
  private final Cache<ChangeKey, Long> windowStartByChange;
  private final Cache<ChangeKey, Integer> repairsByChange;

  InheritedFieldPropagationCheck(StatusReader statusReader, LastChange lastChange) {
    this(
        (check, delay) -> CHECKER.schedule(check, delay.toMillis(), TimeUnit.MILLISECONDS),
        statusReader,
        SearchIndexRetryQueue::enqueueWithPropagation,
        lastChange,
        Ticker.systemTicker(),
        Metrics.globalRegistry);
  }

  InheritedFieldPropagationCheck(
      Scheduler scheduler,
      StatusReader statusReader,
      Repair repair,
      LastChange lastChange,
      Ticker ticker,
      MeterRegistry meters) {
    this.repairsByChange = boundedCache(ticker);
    this.windowStartByChange = boundedCache(ticker);
    this.scheduler = scheduler;
    this.statusReader = statusReader;
    this.repair = repair;
    this.lastChange = lastChange;
    this.ticker = ticker;
    this.meters = meters;
  }

  private static <V> Cache<ChangeKey, V> boundedCache(Ticker ticker) {
    return Caffeine.newBuilder()
        .maximumSize(10_000)
        .expireAfterWrite(REPAIR_WINDOW.multipliedBy(2))
        .ticker(ticker)
        .build();
  }

  /** Checks the tasks one propagation of {@code change} submitted, as one outcome. */
  void watch(
      List<String> taskIds, EntityInterface<?> parent, ChangeDescription change, Origin origin) {
    Set<String> running = new LinkedHashSet<>(taskIds);
    running.remove(null);
    if (!running.isEmpty() && parent != null) {
      if (watched.incrementAndGet() > MAX_WATCHED_PROPAGATIONS) {
        watched.decrementAndGet();
        reportUnchecked(running);
      } else {
        Watch watch = new Watch(running, List.of(), parent, change, origin, FIRST_CHECK);
        scheduler.schedule(() -> check(watch), FIRST_CHECK);
      }
    }
  }

  // Logged on the first and every thousandth propagation left unchecked, so a burst cannot flood
  // the log.
  private void reportUnchecked(Set<String> taskIds) {
    long count = unchecked.incrementAndGet();
    if (count == 1 || count % MAX_WATCHED_PROPAGATIONS == 0) {
      LOG.warn(
          "{} propagation(s), most recently tasks {}, went unchecked: {} were already being checked",
          count,
          taskIds,
          MAX_WATCHED_PROPAGATIONS);
    }
  }

  private void check(Watch watch) {
    Watch read = readStatuses(watch);
    if (read.running().isEmpty()) {
      watched.decrementAndGet();
      conclude(read);
    } else if (read.waited().compareTo(DEADLINE) >= 0) {
      watched.decrementAndGet();
      LOG.warn(
          "Propagation tasks {} for {} did not finish within {}; their outcome is unknown",
          read.running(),
          read.parent().getId(),
          DEADLINE);
    } else {
      Duration delay = nextDelay(read.waited());
      Watch next =
          new Watch(
              read.running(),
              read.finished(),
              read.parent(),
              read.change(),
              read.origin(),
              read.waited().plus(delay));
      scheduler.schedule(() -> check(next), delay);
    }
  }

  private Watch readStatuses(Watch watch) {
    Set<String> running = new LinkedHashSet<>();
    List<ChildUpdateStatus> finished = new ArrayList<>(watch.finished());
    for (String taskId : watch.running()) {
      ChildUpdateStatus status = readStatus(taskId);
      if (status.finished()) {
        finished.add(status);
      } else {
        running.add(taskId);
      }
    }
    return new Watch(
        running, finished, watch.parent(), watch.change(), watch.origin(), watch.waited());
  }

  private static Duration nextDelay(Duration waited) {
    Duration doubled = waited.multipliedBy(2);
    return doubled.compareTo(LONGEST_CHECK_INTERVAL) > 0 ? LONGEST_CHECK_INTERVAL : doubled;
  }

  // The engine checked here is often the one under load, so a read that fails is tried again on the
  // next check rather than taken as the task's outcome.
  private ChildUpdateStatus readStatus(String taskId) {
    ChildUpdateStatus status;
    try {
      status = statusReader.read(taskId);
    } catch (IOException | RuntimeException e) {
      LOG.debug("Could not read propagation task {}: {}", taskId, e.getMessage());
      status = ChildUpdateStatus.running();
    }
    return status;
  }

  // A script error recurs on every replay of the same script, and each replay spends the engine's
  // compile budget again, so it is reported once instead of queued. A replay built from a parent
  // that changed again before the replay's tasks ran may have written the older value, so it is
  // replayed once more from the parent as it is now.
  private void conclude(Watch watch) {
    List<String> replayable = failuresOf(watch, true);
    List<String> scriptErrors = failuresOf(watch, false);
    if (!scriptErrors.isEmpty()) {
      LOG.error(
          "Propagation of {} failed with a script error; not replaying it: {}",
          watch.parent().getId(),
          String.join("; ", scriptErrors));
    }
    if (!replayable.isEmpty()) {
      meters.counter(INCOMPLETE_METRIC, "origin", watch.origin().name()).increment();
      queueRepair(watch, String.join("; ", replayable));
    } else if (watch.origin() == Origin.REPLAY && parentChangedSince(watch.parent())) {
      queueRepair(watch, "the parent changed while it was replayed");
    }
  }

  private static List<String> failuresOf(Watch watch, boolean replayable) {
    return watch.finished().stream()
        .filter(status -> status.failed() && status.replayable() == replayable)
        .map(ChildUpdateStatus::failure)
        .toList();
  }

  private boolean parentChangedSince(EntityInterface<?> parent) {
    Long current;
    try {
      current = lastChange.of(parent);
    } catch (RuntimeException e) {
      LOG.debug("Could not read when {} last changed: {}", parent.getId(), e.getMessage());
      current = parent.getUpdatedAt();
    }
    return current != null && !Objects.equals(current, parent.getUpdatedAt());
  }

  private void queueRepair(Watch watch, String reason) {
    ChangeKey key = new ChangeKey(watch.parent().getId(), previousVersionOf(watch.change()));
    int repairs = countRepair(key);
    if (repairs <= MAX_REPAIRS_PER_CHANGE) {
      LOG.warn(
          "Propagation of {} was incomplete ({}); queueing it for replay",
          watch.parent().getId(),
          reason);
      repair.queue(
          watch.parent(), watch.change(), "propagateInheritedFields: %s".formatted(reason));
    } else {
      deferRepair(watch, key, repairs, reason);
    }
  }

  // Past the cap the change is not replayed again within its window: one replay is scheduled for
  // when the window ends, and that replay opens a new window.
  private void deferRepair(Watch watch, ChangeKey key, int repairs, String reason) {
    meters.counter(CAPPED_METRIC).increment();
    if (repairs == MAX_REPAIRS_PER_CHANGE + 1) {
      Duration delay = remainingWindow(key);
      LOG.warn(
          "Propagation of {} was incomplete {} times within {}; replaying it again in {}: {}",
          watch.parent().getId(),
          repairs,
          REPAIR_WINDOW,
          delay,
          reason);
      scheduler.schedule(() -> replayAfterWindow(watch, key, reason), delay);
    } else {
      LOG.debug(
          "Propagation of {} is past its repair cap, a replay is already scheduled: {}",
          watch.parent().getId(),
          reason);
    }
  }

  private void replayAfterWindow(Watch watch, ChangeKey key, String reason) {
    openWindow(key);
    repair.queue(
        watch.parent(),
        watch.change(),
        "propagateInheritedFields (deferred past the repair cap): %s".formatted(reason));
  }

  private Duration remainingWindow(ChangeKey key) {
    Long started = windowStartByChange.getIfPresent(key);
    long elapsed = started == null ? 0 : ticker.read() - started;
    Duration remaining = REPAIR_WINDOW.minusNanos(elapsed);
    return remaining.isNegative() ? Duration.ZERO : remaining;
  }

  private static Double previousVersionOf(ChangeDescription change) {
    return change == null ? null : change.getPreviousVersion();
  }

  private synchronized int countRepair(ChangeKey key) {
    Long started = windowStartByChange.getIfPresent(key);
    boolean windowEnded = started == null || ticker.read() - started >= REPAIR_WINDOW.toNanos();
    if (windowEnded && !isDeferred(key)) {
      windowStartByChange.put(key, ticker.read());
      repairsByChange.invalidate(key);
    }
    Integer previous = repairsByChange.getIfPresent(key);
    int repairs = (previous == null ? 0 : previous) + 1;
    repairsByChange.put(key, repairs);
    return repairs;
  }

  // A change past its cap keeps its count until its deferred replay runs, however late, so that
  // incomplete tasks arriving meanwhile do not schedule a second one.
  private boolean isDeferred(ChangeKey key) {
    Integer repairs = repairsByChange.getIfPresent(key);
    return repairs != null && repairs > MAX_REPAIRS_PER_CHANGE;
  }

  private synchronized void openWindow(ChangeKey key) {
    windowStartByChange.put(key, ticker.read());
    repairsByChange.invalidate(key);
  }
}
