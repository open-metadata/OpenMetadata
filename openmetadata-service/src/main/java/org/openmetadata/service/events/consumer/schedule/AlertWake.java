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

package org.openmetadata.service.events.consumer.schedule;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;

/**
 * Runs the alerts that wait for new change events as soon as one is committed, so their own poll
 * is only the fallback (ADR:2026-12-27-the-workflow-alert-wakes-on-insert). A wake goes through the
 * alert's one wake trigger in the clustered job store ({@link AlertJobs#wake}): whichever server
 * wrote the event, any server may run the tick, and a tick already running holds it until it ends.
 *
 * <p>Requests are coalesced: at most one wake per {@link #WAKE_GAP_MS} per server, and every
 * request is followed by a wake that starts after it.
 */
@Slf4j
public final class AlertWake {
  /** The alerts a committed change event wakes, by name. */
  static final Set<String> WOKEN_ON_INSERT = Set.of("WorkflowEventConsumer");

  /** The poll these alerts used to run, so a burst of events costs no more than it did. */
  static final long WAKE_GAP_MS = 1_000L;

  private static volatile AlertWake started;
  private static volatile ScheduledExecutorService executor;

  private final Scheduler scheduler;
  private final Function<String, Optional<UUID>> alertIdByName;
  private final BiConsumer<Runnable, Long> runLater;
  private final LongSupplier clock;
  private final AtomicBoolean pending = new AtomicBoolean();
  // Bounded by WOKEN_ON_INSERT: one id per name.
  private final Map<String, UUID> alertIds = new ConcurrentHashMap<>();
  private volatile long lastWakeAt = Long.MIN_VALUE / 2;

  AlertWake(
      Scheduler scheduler,
      Function<String, Optional<UUID>> alertIdByName,
      BiConsumer<Runnable, Long> runLater,
      LongSupplier clock) {
    this.scheduler = scheduler;
    this.alertIdByName = alertIdByName;
    this.runLater = runLater;
    this.clock = clock;
  }

  /** Wakes through the server's alert scheduler, from a thread of its own. */
  static void startOn(Scheduler scheduler) {
    ScheduledExecutorService wakes =
        Executors.newSingleThreadScheduledExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "alert-wake");
              thread.setDaemon(true);
              return thread;
            });
    executor = wakes;
    start(
        new AlertWake(
            scheduler,
            alertName ->
                storedIds(Entity.getEntityRepository(Entity.EVENT_SUBSCRIPTION)).apply(alertName),
            (task, delayMs) -> wakes.schedule(task, delayMs, TimeUnit.MILLISECONDS),
            System::currentTimeMillis));
  }

  static void start(AlertWake wake) {
    started = wake;
  }

  static void stop() {
    started = null;
    ScheduledExecutorService wakes = executor;
    executor = null;
    if (wakes != null) {
      wakes.shutdownNow();
    }
  }

  /**
   * A change event was written on this handle. Inside a transaction the alerts are woken once it
   * commits, and never when it rolls back; under autocommit the event is committed already.
   */
  public static void changeEventWritten(Handle handle) {
    if (handle.isInTransaction()) {
      handle.afterCommit(AlertWake::requestWake);
    } else {
      requestWake();
    }
  }

  /**
   * The alert's tick ended before the newest event, held by its batch, its byte budget or a gap:
   * it runs again as soon as the one-second poll would have run it, rather than at its fallback.
   */
  public static void behindNewest(EventSubscription alert) {
    if (alert.getName() != null && WOKEN_ON_INSERT.contains(alert.getName())) {
      requestWake();
    }
  }

  private static void requestWake() {
    AlertWake wake = started;
    if (wake != null) {
      wake.requested();
    }
  }

  void requested() {
    if (pending.compareAndSet(false, true)) {
      scheduleWake(Math.max(0L, lastWakeAt + WAKE_GAP_MS - clock.getAsLong()));
    }
  }

  // The event is already written: a wake that cannot be scheduled, as while the server stops,
  // must not fail the write, and the poll still reads the event.
  private void scheduleWake(long delayMs) {
    try {
      runLater.accept(this::wake, delayMs);
    } catch (RejectedExecutionException stopping) {
      pending.set(false);
      LOG.debug("Alert wake not scheduled; the poll picks the events up", stopping);
    }
  }

  // The time is published before pending is released, so a request let in by the release
  // measures its gap from this wake. Released before the triggers are written, so an event
  // committed meanwhile asks for a wake of its own rather than relying on this one.
  void wake() {
    lastWakeAt = clock.getAsLong();
    pending.set(false);
    WOKEN_ON_INSERT.forEach(this::wake);
  }

  // A cached id that wakes nothing may name an alert recreated since: read it again, once.
  private void wake(String alertName) {
    Optional<UUID> cached = Optional.ofNullable(alertIds.get(alertName));
    boolean woken = cached.isPresent() && wakeJob(cached.get());
    if (!woken) {
      alertIds.remove(alertName);
      Optional<UUID> stored = storedIdOrEmpty(alertName);
      stored.ifPresent(alertId -> alertIds.put(alertName, alertId));
      stored.ifPresent(this::wakeJob);
    }
  }

  private boolean wakeJob(UUID alertId) {
    boolean woken = false;
    try {
      AlertJobs.wake(scheduler, alertId);
      woken = true;
    } catch (SchedulerException | RuntimeException e) {
      LOG.debug("Alert {} not woken; its poll picks the events up", alertId, e);
    }
    return woken;
  }

  private Optional<UUID> storedIdOrEmpty(String alertName) {
    Optional<UUID> alertId = Optional.empty();
    try {
      alertId = alertIdByName.apply(alertName);
    } catch (RuntimeException e) {
      LOG.debug("Alert {} could not be read; its poll picks the events up", alertName, e);
    }
    return alertId;
  }

  /**
   * The id stored under an alert's name, read past the entity cache: a retry follows a wake that
   * missed, and a cached copy may still name the alert it replaced.
   */
  static Function<String, Optional<UUID>> storedIds(EntityRepository<?> alerts) {
    return alertName ->
        Optional.of(alerts.findByName(alertName, Include.NON_DELETED, false).getId());
  }
}
