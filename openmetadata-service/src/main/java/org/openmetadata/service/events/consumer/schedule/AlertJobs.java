/*
 *  Copyright 2021 Collate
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

import com.google.common.util.concurrent.Striped;
import java.util.Collection;
import java.util.Date;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.service.events.consumer.AlertRows;
import org.openmetadata.service.events.consumer.ConsumerJob;
import org.openmetadata.service.events.consumer.ledger.AlertRecord;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.ObjectAlreadyExistsException;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;

/**
 * The one writer of alert jobs. Whatever changed, an alert's job is brought in step with its
 * stored row: scheduled when the row is enabled, removed when it is disabled or gone. Every job is
 * stored with {@link ConsumerJob}, the runtime's own job, and carries no data; the tick runs the
 * consumer the row names.
 *
 * <p>The decision is taken from the stored row, never from a copy a caller holds: two saves can
 * commit in one order and reach here in the other, and a disable arriving last would otherwise
 * delete the job an enable had just written. A lock per alert orders this server's callers, and
 * the row is read again after applying, so a peer that committed in between is caught too.
 *
 * <p>It also owns how an alert job is named: by the canonical text of its alert's id, the only
 * form it writes. {@link #alertIdOf(JobKey)} reads that name back, and any other key names no
 * alert.
 */
@Slf4j
public final class AlertJobs {
  public static final String JOB_GROUP = "OMAlertJobGroup";
  public static final String TRIGGER_GROUP = "OMAlertJobGroup";
  // Apart from the timetable, which the reconciler reads by its own key.
  static final String WAKE_GROUP = "OMAlertWakeGroup";
  private static final int PRINTABLE_LENGTH = 64;

  // Bounded by construction rather than a per-id map that grows with the catalog.
  private static final Striped<Lock> LOCKS = Striped.lock(64);
  // A peer committing mid-flight costs one more round; the bound stops a row rewritten in a tight
  // loop from spinning here forever.
  private static final int SETTLE_ATTEMPTS = 3;

  private static volatile AlertJobs started;

  private final Scheduler scheduler;
  private final AlertJobView view;

  private AlertJobs(Scheduler scheduler) {
    this.scheduler = scheduler;
    this.view = new AlertJobView(scheduler);
  }

  static void start(Scheduler scheduler) {
    started = new AlertJobs(scheduler);
  }

  static void stop() {
    started = null;
  }

  /**
   * Brings the alert's job in step with its stored row. Does nothing while the scheduler is not
   * running, as during a migration, and never throws: a job it could not write is repaired by the
   * reconciler.
   */
  public static void converge(UUID alertId) {
    AlertJobs jobs = started;
    if (jobs != null) {
      try {
        jobs.settle(alertId);
      } catch (SchedulerException | RuntimeException e) {
        LOG.warn("Alert {} not scheduled; the reconciler repairs it", alertId, e);
      }
    }
  }

  /** As {@link #converge}, but a scheduler that fails is left to the caller, which counts it. */
  static void convergeOrThrow(UUID alertId) throws SchedulerException {
    AlertJobs jobs = started;
    if (jobs != null) {
      jobs.settle(alertId);
    }
  }

  /**
   * Converges once the unit of work that changed the row has committed, and not at all when it
   * rolls back. A save or a delete nested in an outer one, such as an owned alert saved with its
   * owner, waits for the outer commit. With no unit of work open, the row is already committed and
   * it converges at once.
   */
  public static void convergeAfterCommit(UUID alertId) {
    PostCommitActionQueue.runOrDefer(() -> converge(alertId));
  }

  public static void convergeAll(Collection<UUID> alertIds) {
    alertIds.forEach(AlertJobs::converge);
  }

  /**
   * Restarts the tick's alert one poll interval from now when the tick ended past the alert's next
   * slot. Written from the stored row under the alert's lock, like every other trigger write, and
   * written again from the row when a save moved it meanwhile.
   */
  public static void restartIfBehind(JobExecutionContext tick) throws SchedulerException {
    AlertJobs jobs = started;
    Optional<UUID> alertId = jobs == null ? Optional.empty() : alertOf(tick);
    if (alertId.isPresent()) {
      jobs.restart(alertId.get(), System.currentTimeMillis());
    }
  }

  /** The alert's trigger restarted one poll interval from now, when the stored one is behind. */
  static Optional<Trigger> restarted(Trigger stored, EventSubscription row, long now) {
    boolean restart = EventSubscriptionScheduler.behind(stored, now) && shouldBeScheduled(row);
    return restart
        ? Optional.of(
            trigger(row, new Date(now + TimeUnit.SECONDS.toMillis(row.getPollInterval()))))
        : Optional.empty();
  }

  /**
   * Runs a tick that stopped for its time budget again at once, from the scheduler that ran it,
   * through the alert's one wake trigger: budget stops and wakes asked for meanwhile share it, so
   * a run of stops leaves one trigger behind, not one per stop. A job that names no alert, which
   * has no wake trigger, gets a one-off trigger of its own.
   */
  public static void runAgainNow(JobExecutionContext tick) throws SchedulerException {
    Optional<UUID> alertId = alertOf(tick);
    if (alertId.isPresent()) {
      wake(tick.getScheduler(), alertId.get());
    } else {
      tick.getScheduler().triggerJob(tick.getJobDetail().getKey());
    }
  }

  /**
   * Runs the alert's job once more, soon, through the alert's one wake trigger, so a cluster holds
   * at most one wake per alert however many servers ask. A wake still waiting to fire covers the
   * request: the tick it starts has not read yet. A wake that has fired belongs to a tick that may
   * have read already, so it is written again and fires once that tick ends; so is a wake that
   * cannot fire. Quartz keeps a fired trigger written again during its tick
   * (ADR:2026-12-27-the-workflow-alert-wakes-on-insert).
   */
  static void wake(Scheduler scheduler, UUID alertId) throws SchedulerException {
    if (!wakeCovers(scheduler, alertId)) {
      writeWake(scheduler, alertId, storedJobKey(scheduler, alertId));
    }
  }

  private static boolean wakeCovers(Scheduler scheduler, UUID alertId) throws SchedulerException {
    Trigger stored = scheduler.getTrigger(wakeKey(alertId));
    return stored != null && stored.getNextFireTime() != null && isWaiting(scheduler, alertId);
  }

  // The wake keeps the alert's canonical name but names the job by the key it is stored under:
  // a case-insensitive store reads a case variant of the id as the alert's job, and Quartz
  // rewrites a trigger only with one for that job's own key.
  private static void writeWake(Scheduler scheduler, UUID alertId, JobKey job)
      throws SchedulerException {
    Trigger wake =
        TriggerBuilder.newTrigger().withIdentity(wakeKey(alertId)).forJob(job).startNow().build();
    if (scheduler.rescheduleJob(wakeKey(alertId), wake) == null) {
      scheduleUnlessAPeerDid(scheduler, wake);
    }
  }

  private static JobKey storedJobKey(Scheduler scheduler, UUID alertId) throws SchedulerException {
    return new AlertJobView(scheduler).job(alertId).map(JobDetail::getKey).orElse(jobKey(alertId));
  }

  // Waiting to fire, or held behind the alert's running tick. A wake whose job Quartz could not
  // load is left in ERROR with its fire time still set and never fires, so it is written again.
  private static boolean isWaiting(Scheduler scheduler, UUID alertId) throws SchedulerException {
    Trigger.TriggerState state = scheduler.getTriggerState(wakeKey(alertId));
    return state == Trigger.TriggerState.NORMAL || state == Trigger.TriggerState.BLOCKED;
  }

  private static void scheduleUnlessAPeerDid(Scheduler scheduler, Trigger wake)
      throws SchedulerException {
    try {
      scheduler.scheduleJob(wake);
    } catch (ObjectAlreadyExistsException peerWokeIt) {
      LOG.debug("Alert wake {} was written by another server", wake.getKey(), peerWokeIt);
    }
  }

  static AlertJobView view() {
    return started.view;
  }

  static JobKey jobKey(UUID alertId) {
    return new JobKey(alertId.toString(), JOB_GROUP);
  }

  static TriggerKey triggerKey(UUID alertId) {
    return new TriggerKey(alertId.toString(), TRIGGER_GROUP);
  }

  static TriggerKey wakeKey(UUID alertId) {
    return new TriggerKey(alertId.toString(), WAKE_GROUP);
  }

  // UUID.fromString also reads forms such as "1-2-3-4-5" or upper case, which are other keys.
  static Optional<UUID> alertIdOf(String name) {
    return parse(name).filter(id -> id.toString().equals(name));
  }

  static Optional<UUID> alertIdOf(JobKey key) {
    return JOB_GROUP.equals(key.getGroup()) ? alertIdOf(key.getName()) : Optional.empty();
  }

  /**
   * The alert a tick runs for. A name in another form than the one written here runs only when the
   * job store reads it as that alert's own job, as a case-insensitive store does for a case variant.
   */
  public static Optional<UUID> alertOf(JobExecutionContext tick) throws SchedulerException {
    JobKey key = tick.getJobDetail().getKey();
    Optional<UUID> named = alertIdOf(key);
    return named.isPresent() ? named : storedAs(key, tick.getScheduler());
  }

  /** A key as it goes into a log line: bounded, and unable to start a line of its own. */
  public static String printable(String key) {
    String bounded =
        key.length() > PRINTABLE_LENGTH ? key.substring(0, PRINTABLE_LENGTH) + "..." : key;
    return bounded.replaceAll("\\p{Cntrl}", "?");
  }

  private static Optional<UUID> storedAs(JobKey key, Scheduler scheduler)
      throws SchedulerException {
    Optional<UUID> id = JOB_GROUP.equals(key.getGroup()) ? parse(key.getName()) : Optional.empty();
    boolean sameJob =
        id.isPresent()
            && new AlertJobView(scheduler)
                .job(id.get())
                .map(stored -> key.equals(stored.getKey()))
                .orElse(false);
    return sameJob ? id : Optional.empty();
  }

  private static Optional<UUID> parse(String name) {
    try {
      return Optional.ofNullable(name).map(UUID::fromString);
    } catch (IllegalArgumentException notAnId) {
      return Optional.empty();
    }
  }

  private void restart(UUID alertId, long now) throws SchedulerException {
    Lock lock = LOCKS.get(alertId);
    lock.lock();
    try {
      // A trigger written meanwhile has never fired, so it cannot turn behind: one that is not
      // behind now needs no row, and an idle tick reads none.
      if (EventSubscriptionScheduler.behind(scheduler.getTrigger(triggerKey(alertId)), now)) {
        restartFromRow(alertId, now);
      }
    } finally {
      lock.unlock();
    }
  }

  // The row first and the trigger after it, so a save landing in between is seen in the trigger.
  private void restartFromRow(UUID alertId, long now) throws SchedulerException {
    EventSubscription stored = AlertRows.readOrNull(alertId);
    Optional<Trigger> restarted = restarted(scheduler.getTrigger(triggerKey(alertId)), stored, now);
    if (restarted.isPresent()) {
      scheduler.rescheduleJob(triggerKey(alertId), restarted.get());
      settleIfMoved(alertId, stored);
    }
  }

  // A save on another node may have written its own trigger meanwhile: its row wins.
  private void settleIfMoved(UUID alertId, EventSubscription restartedFrom)
      throws SchedulerException {
    if (!Objects.equals(versionOf(restartedFrom), versionOf(AlertRows.readOrNull(alertId)))) {
      settle(alertId);
    }
  }

  private void settle(UUID alertId) throws SchedulerException {
    Lock lock = LOCKS.get(alertId);
    lock.lock();
    try {
      boolean settled = false;
      for (int attempt = 1; attempt <= SETTLE_ATTEMPTS && !settled; attempt++) {
        EventSubscription stored = AlertRows.readOrNull(alertId);
        apply(alertId, stored);
        settled = isSettled(alertId, stored);
      }
      if (!settled) {
        LOG.warn(
            "Alert {} kept changing while it was scheduled; the reconciler repairs it", alertId);
      }
    } finally {
      lock.unlock();
    }
  }

  /** Settled means the row has not moved since the decision was taken and the job store agrees. */
  private boolean isSettled(UUID alertId, EventSubscription applied) throws SchedulerException {
    EventSubscription current = AlertRows.readOrNull(alertId);
    return Objects.equals(versionOf(applied), versionOf(current))
        && scheduler.checkExists(jobKey(alertId)) == shouldBeScheduled(current);
  }

  private void apply(UUID alertId, EventSubscription stored) throws SchedulerException {
    if (shouldBeScheduled(stored)) {
      // Rows first: a tick that finds no position row does nothing.
      AlertRecord.start(stored);
      // One job-store transaction writes the job and its trigger, so there is no moment without a
      // job, and a peer writing the same keys cannot interleave.
      scheduler.scheduleJob(job(alertId), Set.of(trigger(stored)), true);
    } else {
      remove(alertId);
      LOG.info("Alert {} is disabled or gone, so it has no job", alertId);
    }
  }

  /**
   * {@link Scheduler#deleteJob} lists a job's triggers and then unschedules them in separate
   * transactions, so it fails when a trigger it just listed is already gone. Dropping the trigger
   * first leaves it nothing to unschedule. If it fails even so, a writer on another node has
   * installed a pair under this key since, and deleting that would undo newer work, so it stops
   * and the settle loop decides.
   */
  private void remove(UUID alertId) throws SchedulerException {
    scheduler.unscheduleJob(triggerKey(alertId));
    scheduler.unscheduleJob(wakeKey(alertId));
    try {
      scheduler.deleteJob(jobKey(alertId));
    } catch (SchedulerException lostRace) {
      LOG.debug("Alert job {} changed while being removed", alertId, lostRace);
    }
  }

  private static boolean shouldBeScheduled(EventSubscription stored) {
    return stored != null && !Boolean.FALSE.equals(stored.getEnabled());
  }

  private static Double versionOf(EventSubscription stored) {
    return stored == null ? null : stored.getVersion();
  }

  private static JobDetail job(UUID alertId) {
    return JobBuilder.newJob(ConsumerJob.class).withIdentity(jobKey(alertId)).build();
  }

  static Trigger trigger(EventSubscription stored) {
    return trigger(stored, new Date());
  }

  private static Trigger trigger(EventSubscription stored, Date startAt) {
    return TriggerBuilder.newTrigger()
        .withIdentity(triggerKey(stored.getId()))
        .withSchedule(EventSubscriptionScheduler.pollerSchedule(stored.getPollInterval()))
        .startAt(startAt)
        .build();
  }
}
