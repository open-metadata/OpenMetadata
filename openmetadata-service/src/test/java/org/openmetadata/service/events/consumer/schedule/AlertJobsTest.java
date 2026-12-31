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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.service.events.consumer.AlertRows;
import org.openmetadata.service.events.consumer.ConsumerJob;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleTrigger;
import org.quartz.Trigger;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.spi.OperableTrigger;

/**
 * An alert's job follows the commit of the unit of work that changed its row, and is named in the
 * one form that is read back as that alert.
 */
class AlertJobsTest {
  private final UUID alertId = UUID.randomUUID();
  private final List<Scheduler> schedulers = new ArrayList<>();

  @AfterEach
  void closeTheUnitOfWork() throws SchedulerException {
    PostCommitActionQueue.clear();
    AlertJobs.stop();
    for (Scheduler scheduler : schedulers) {
      scheduler.shutdown();
    }
  }

  // An idle tick ends well before its next slot: the timetable needs nothing from the row.
  @Test
  void aTickThatEndsOnTimeReadsNoAlertRowAndKeepsItsTimetable() throws SchedulerException {
    long nextSlot = System.currentTimeMillis() + 20_000L;
    EventSubscription alert = alert();
    Scheduler scheduler = storingFiredTrigger(alert, nextSlot);
    AlertJobs.start(scheduler);
    AtomicInteger rowReads = new AtomicInteger();

    try (MockedStatic<AlertRows> rows = mockStatic(AlertRows.class)) {
      rows.when(() -> AlertRows.readOrNull(alertId)).thenAnswer(read -> counted(rowReads, alert));
      AlertJobs.restartIfBehind(tick(AlertJobs.jobKey(alertId), scheduler));
    }

    assertEquals(0, rowReads.get(), "an on-time trigger needs no row");
    assertEquals(
        new Date(nextSlot),
        scheduler.getTrigger(AlertJobs.triggerKey(alertId)).getNextFireTime(),
        "the next slot stays where it was");
  }

  @Test
  void aTickThatEndsBehindRestartsOneIntervalFromNowFromTheRow() throws SchedulerException {
    EventSubscription alert = alert();
    Scheduler scheduler = storingFiredTrigger(alert, System.currentTimeMillis() - 60_000L);
    AlertJobs.start(scheduler);
    AtomicInteger rowReads = new AtomicInteger();
    long before = System.currentTimeMillis();

    try (MockedStatic<AlertRows> rows = mockStatic(AlertRows.class)) {
      rows.when(() -> AlertRows.readOrNull(alertId)).thenAnswer(read -> counted(rowReads, alert));
      AlertJobs.restartIfBehind(tick(AlertJobs.jobKey(alertId), scheduler));
    }

    Trigger restarted = scheduler.getTrigger(AlertJobs.triggerKey(alertId));
    assertEquals(2, rowReads.get(), "the row to restart from, then the row to compare against");
    assertTrue(
        restarted.getNextFireTime().getTime() >= before + 30_000L,
        "next slot " + restarted.getNextFireTime() + " is one interval after the tick");
    assertEquals(30_000L, ((SimpleTrigger) restarted).getRepeatInterval());
  }

  // Jobs stored by earlier releases live under these names, and must still be found.
  @Test
  void jobsLiveWhereEarlierReleasesStoredThem() {
    assertEquals("OMAlertJobGroup", AlertJobs.JOB_GROUP);
    assertEquals("OMAlertJobGroup", AlertJobs.TRIGGER_GROUP);
  }

  // With no unit of work open, the row is already committed.
  @Test
  void withNoUnitOfWorkItConvergesAtOnce() {
    try (MockedStatic<AlertJobs> jobs = mockStatic(AlertJobs.class, CALLS_REAL_METHODS)) {
      jobs.when(() -> AlertJobs.converge(any())).thenAnswer(ask -> null);

      AlertJobs.convergeAfterCommit(alertId);

      jobs.verify(() -> AlertJobs.converge(alertId));
    }
  }

  // UUID.fromString reads every one of these, but each is another key than the one written.
  @Test
  void onlyTheCanonicalTextOfAnIdNamesAnAlert() {
    assertEquals(Optional.of(alertId), AlertJobs.alertIdOf(AlertJobs.jobKey(alertId)));
    String canonical = alertId.toString();
    for (String other :
        List.of(canonical.toUpperCase(Locale.ROOT), " " + canonical, "1-2-3-4-5", "stray", "")) {
      assertEquals(Optional.empty(), AlertJobs.alertIdOf(new JobKey(other, AlertJobs.JOB_GROUP)));
    }
    assertEquals(Optional.empty(), AlertJobs.alertIdOf((String) null));
    assertEquals(Optional.empty(), AlertJobs.alertIdOf(new JobKey(canonical, "OtherGroup")));
  }

  // A case-insensitive store reads a case variant as the alert's own row; a strict one does not.
  @Test
  void aVariantIsTheAlertsJobOnlyWhenTheStoreReadsItAsOne() throws SchedulerException {
    JobKey variant = new JobKey(alertId.toString().toUpperCase(Locale.ROOT), AlertJobs.JOB_GROUP);

    assertEquals(Optional.of(alertId), AlertJobs.alertOf(tick(variant, storing(variant))));
    assertEquals(
        Optional.empty(), AlertJobs.alertOf(tick(variant, storing(AlertJobs.jobKey(alertId)))));
    assertEquals(Optional.empty(), AlertJobs.alertOf(tick(variant, storing(null))));
  }

  @Test
  void aStoreThatCannotAnswerLeavesTheTickUndecided() throws SchedulerException {
    Scheduler scheduler = mock(Scheduler.class);
    when(scheduler.getJobDetail(any())).thenThrow(new SchedulerException("store down"));
    JobKey variant = new JobKey(alertId.toString().toUpperCase(Locale.ROOT), AlertJobs.JOB_GROUP);

    assertThrows(SchedulerException.class, () -> AlertJobs.alertOf(tick(variant, scheduler)));
  }

  @Test
  void aKeyInALogLineIsBoundedAndCannotStartALine() {
    assertEquals("stray?line", AlertJobs.printable("stray\nline"));
    assertEquals(67, AlertJobs.printable("x".repeat(190)).length());
  }

  private EventSubscription alert() {
    return new EventSubscription().withId(alertId).withPollInterval(30).withVersion(0.1);
  }

  private static EventSubscription counted(AtomicInteger reads, EventSubscription alert) {
    reads.incrementAndGet();
    return alert;
  }

  // A trigger that has fired and next fires at the given time, as a tick leaves it.
  private Scheduler storingFiredTrigger(EventSubscription alert, long nextFireAt)
      throws SchedulerException {
    OperableTrigger trigger = (OperableTrigger) AlertJobs.trigger(alert);
    trigger.setStartTime(new Date(nextFireAt));
    trigger.setPreviousFireTime(new Date(nextFireAt - 30_000L));
    Properties properties = new Properties();
    properties.put("org.quartz.scheduler.instanceName", "alert-jobs-" + UUID.randomUUID());
    properties.put("org.quartz.scheduler.skipUpdateCheck", "true");
    properties.put("org.quartz.threadPool.class", "org.quartz.simpl.SimpleThreadPool");
    properties.put("org.quartz.threadPool.threadCount", "1");
    properties.put("org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore");
    StdSchedulerFactory factory = new StdSchedulerFactory();
    factory.initialize(properties);
    Scheduler scheduler = factory.getScheduler();
    scheduler.scheduleJob(
        JobBuilder.newJob(ConsumerJob.class).withIdentity(AlertJobs.jobKey(alertId)).build(),
        trigger);
    schedulers.add(scheduler);
    return scheduler;
  }

  private Scheduler storing(JobKey stored) throws SchedulerException {
    Scheduler scheduler = mock(Scheduler.class);
    JobDetail job =
        stored == null ? null : JobBuilder.newJob(ConsumerJob.class).withIdentity(stored).build();
    when(scheduler.getJobDetail(AlertJobs.jobKey(alertId))).thenReturn(job);
    return scheduler;
  }

  private static JobExecutionContext tick(JobKey key, Scheduler scheduler) {
    JobExecutionContext tick = mock(JobExecutionContext.class);
    when(tick.getJobDetail())
        .thenReturn(JobBuilder.newJob(ConsumerJob.class).withIdentity(key).build());
    when(tick.getScheduler()).thenReturn(scheduler);
    return tick;
  }
}
