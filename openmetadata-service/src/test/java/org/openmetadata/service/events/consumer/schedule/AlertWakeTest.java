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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.ConsumerJob;
import org.openmetadata.service.jdbi3.EventSubscriptionRepository;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleTrigger;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.spi.OperableTrigger;

/** A committed change event runs the alerts that wait for one, through the shared job store. */
class AlertWakeTest {
  private static final String SEED = "json/data/eventsubscription/WorkflowEvents.json";
  private static final long ONE_MINUTE_MS = 60_000L;
  private static final long REQUEST_EVERY_MS = 100L;
  private static final long AWAIT_SECONDS = 10L;
  private static final long ONE_HOUR_MS = 3_600_000L;

  private final List<Runnable> scheduledWakes = new ArrayList<>();
  private final List<Long> scheduledDelays = new ArrayList<>();
  private final AtomicLong now = new AtomicLong(10_000L);
  private final AtomicReference<UUID> storedAlertId = new AtomicReference<>(UUID.randomUUID());
  private final List<Scheduler> schedulers = new ArrayList<>();
  private Scheduler scheduler;
  private AlertWake wake;

  @BeforeEach
  void startAStandbyScheduler() throws SchedulerException {
    scheduler = standbyScheduler();
    scheduleAlertJob(storedAlertId.get());
    wake =
        new AlertWake(
            scheduler,
            name -> Optional.of(storedAlertId.get()),
            (task, delayMs) -> {
              scheduledWakes.add(task);
              scheduledDelays.add(delayMs);
            },
            now::get);
  }

  @AfterEach
  void stopTheSchedulers() throws SchedulerException {
    for (Scheduler started : schedulers) {
      started.shutdown(true);
    }
  }

  @Test
  void aCommittedEventWakesTheAlertAtOnce() throws SchedulerException {
    wake.requested();
    scheduledWakes.getFirst().run();

    assertEquals(List.of(0L), scheduledDelays, "the first wake waits for nothing");
    assertNotNull(
        scheduler.getTrigger(AlertJobs.wakeKey(storedAlertId.get())), "the alert's wake trigger");
  }

  @Test
  void eventsWhileAWakeIsPendingShareIt() {
    wake.requested();
    wake.requested();
    wake.requested();

    assertEquals(1, scheduledWakes.size(), "three events before the wake ran need one wake");
  }

  @Test
  void anEventSoonAfterAWakeIsWokenOnceTheGapHasPassed() {
    wake.requested();
    scheduledWakes.getFirst().run();
    now.addAndGet(300L);

    wake.requested();

    assertEquals(List.of(0L, 700L), scheduledDelays, "one wake a second, and none skipped");
  }

  // The entity cache still names the alert that was replaced; the retry reads past it.
  @Test
  void oneRequestWakesAnAlertRecreatedUnderANewIdWhileTheCacheIsStale() throws SchedulerException {
    UUID replaced = storedAlertId.get();
    AlertWake readingTheRepository =
        new AlertWake(
            scheduler,
            AlertWake.storedIds(repositoryCaching(replaced)),
            (task, delayMs) -> task.run(),
            now::get);
    readingTheRepository.requested();
    scheduler.deleteJob(AlertJobs.jobKey(replaced));
    storedAlertId.set(UUID.randomUUID());
    scheduleAlertJob(storedAlertId.get());
    now.addAndGet(5_000L);

    readingTheRepository.requested();

    assertNotNull(
        scheduler.getTrigger(AlertJobs.wakeKey(storedAlertId.get())),
        "the wake that missed the old job reads the stored alert and wakes the new one");
  }

  // Ticks that keep stopping for their budget while events keep arriving: each stop and each
  // event's wake share the alert's one wake trigger, so the alert never holds more than its
  // timetable and that wake, and the run ends one tick after the last stop.
  @Test
  void repeatedBudgetStopsWithOngoingWritesHoldOneWake() throws Exception {
    BudgetStoppedTicks ticks = new BudgetStoppedTicks(storedAlertId.get(), 12);
    Scheduler running = runningScheduler(ticks, BudgetStoppedTicks.class);
    running.scheduleJob(timetableAnHourAway(storedAlertId.get()));

    AlertJobs.wake(running, storedAlertId.get());
    assertTrue(ticks.lastEnded.await(AWAIT_SECONDS, TimeUnit.SECONDS), "the stops run out");
    running.shutdown(true);

    assertEquals(
        13, ticks.runs.get(), "twelve stopped ticks and the one their last wake asked for");
    assertEquals(2, ticks.mostTriggers.get(), "the timetable and one wake, however many stops");
  }

  // A job an earlier release stored under the upper-case form of its alert's id, on a store that
  // reads names without case, as MySQL's default collation does. Quartz rewrites a trigger only
  // with one for the job's own key, so a budget stop with no event written meanwhile must name
  // the job as it is stored, every time the wake it rewrites has fired.
  @Test
  void budgetStopsOnAJobStoredUnderACaseVariantRewriteItsWake() throws SchedulerException {
    JobKey storedAs = caseVariantOf(storedAlertId.get());
    Scheduler store = storeReadingWithoutCase(storedAs);
    JobExecutionContext tick = tickOf(storedAs, store);

    AlertJobs.runAgainNow(tick);
    wakeHasFired(store);
    AlertJobs.runAgainNow(tick);
    AlertJobs.runAgainNow(tick);

    assertEquals(
        List.of(storedAs),
        scheduler.getTriggersOfJob(storedAs).stream().map(Trigger::getJobKey).toList(),
        "one wake, naming the job as it is stored");
  }

  @Test
  void eventWakesOnAJobStoredUnderACaseVariantRewriteItsWake() throws SchedulerException {
    JobKey storedAs = caseVariantOf(storedAlertId.get());
    Scheduler store = storeReadingWithoutCase(storedAs);

    AlertJobs.wake(store, storedAlertId.get());
    wakeHasFired(store);
    AlertJobs.wake(store, storedAlertId.get());

    assertEquals(
        List.of(storedAs),
        scheduler.getTriggersOfJob(storedAs).stream().map(Trigger::getJobKey).toList(),
        "one wake, naming the job as it is stored");
  }

  // Quartz leaves a trigger whose job it could not load in ERROR, its fire time still set. Such a
  // wake never fires; the next request writes it again and the alert runs.
  @Test
  void aWakeLeftInErrorIsWrittenAgainAndTheAlertRuns() throws Exception {
    SlowTick tick = new SlowTick();
    tick.release.countDown();
    Scheduler running = runningScheduler(tick, SlowTick.class);
    running.scheduleJob(wakeAnHourAway(storedAlertId.get()));
    Scheduler reportingError = spy(running);
    doReturn(Trigger.TriggerState.ERROR)
        .when(reportingError)
        .getTriggerState(AlertJobs.wakeKey(storedAlertId.get()));

    AlertJobs.wake(reportingError, storedAlertId.get());

    assertTrue(
        tick.firstStarted.await(AWAIT_SECONDS, TimeUnit.SECONDS),
        "the wake written again runs the alert now, not in an hour");
  }

  @Test
  void aWakeThatCannotBeScheduledNeitherFailsTheWriteNorBlocksTheNext() {
    AtomicInteger refusals = new AtomicInteger(1);
    AlertWake stopping =
        new AlertWake(
            scheduler,
            name -> Optional.of(storedAlertId.get()),
            (task, delayMs) -> refuseOnce(refusals, task),
            now::get);

    stopping.requested();
    stopping.requested();

    assertEquals(1, scheduledWakes.size(), "the request after a refused one is scheduled");
  }

  // Two servers writing events ten times a second each, for a minute, against one job store that
  // never runs the wake: the alert holds its timetable and one wake, not one per request.
  @Test
  void twoWritingServersKeepOneWakeTriggerForAMinute() throws SchedulerException {
    TwoServers run = twoServersRequestingForAMinute();

    assertEquals(2, run.mostTriggers(), "the alert's timetable and a single wake");
    assertTrue(run.wakes() <= 122, run.wakes() + " wakes; at most one a second per server");
  }

  // A slow tick holds the wake asked for while it runs; the wake then runs one more tick, which
  // reads what the slow one may have missed, and only one however often it was asked.
  @Test
  void aWakeAskedForDuringASlowTickRunsOneMoreTickAfterIt() throws Exception {
    SlowTick tick = new SlowTick();
    Scheduler running = runningScheduler(tick, SlowTick.class);
    AlertWake wakeOnRunning =
        new AlertWake(
            running,
            name -> Optional.of(storedAlertId.get()),
            (task, delayMs) -> task.run(),
            now::get);

    wakeOnRunning.requested();
    assertTrue(tick.firstStarted.await(AWAIT_SECONDS, TimeUnit.SECONDS), "the first tick runs");
    now.addAndGet(2_000L);
    wakeOnRunning.requested();
    now.addAndGet(2_000L);
    wakeOnRunning.requested();
    int triggersDuringTheTick =
        running.getTriggersOfJob(AlertJobs.jobKey(storedAlertId.get())).size();
    tick.release.countDown();
    assertTrue(tick.secondEnded.await(AWAIT_SECONDS, TimeUnit.SECONDS), "a trailing tick runs");
    running.shutdown(true);

    assertEquals(1, triggersDuringTheTick, "two requests during the tick hold one wake");
    assertEquals(2, tick.runs.get(), "the slow tick and one trailing tick");
  }

  // A wake that never arrives, such as one for an event written on a server that stopped before
  // waking anyone, is read by the alert's own poll.
  @Test
  void theWorkflowAlertKeepsAThirtySecondPollAsItsFallback() throws IOException {
    EventSubscription seeded = seed();

    assertEquals(Set.of(seeded.getName()), AlertWake.WOKEN_ON_INSERT);
    assertEquals(30_000L, ((SimpleTrigger) AlertJobs.trigger(seeded)).getRepeatInterval());
  }

  private record TwoServers(int mostTriggers, int wakes) {}

  private record Due(long at, Runnable wake) {}

  private TwoServers twoServersRequestingForAMinute() throws SchedulerException {
    List<Due> due = new ArrayList<>();
    AtomicInteger wakes = new AtomicInteger();
    List<AlertWake> servers =
        List.of(serverQueueingInto(due, wakes), serverQueueingInto(due, wakes));
    int mostTriggers = 0;
    for (long at = 0; at <= ONE_MINUTE_MS; at += REQUEST_EVERY_MS) {
      now.set(at);
      servers.forEach(AlertWake::requested);
      runDue(due, at);
      mostTriggers =
          Math.max(
              mostTriggers,
              scheduler.getTriggersOfJob(AlertJobs.jobKey(storedAlertId.get())).size());
    }
    return new TwoServers(mostTriggers, wakes.get());
  }

  private AlertWake serverQueueingInto(List<Due> due, AtomicInteger wakes) {
    return new AlertWake(
        scheduler,
        name -> Optional.of(storedAlertId.get()),
        (task, delayMs) ->
            due.add(
                new Due(
                    now.get() + delayMs,
                    () -> {
                      wakes.incrementAndGet();
                      task.run();
                    })),
        now::get);
  }

  private static void runDue(List<Due> due, long at) {
    List<Due> ready = due.stream().filter(entry -> entry.at() <= at).toList();
    due.removeAll(ready);
    ready.forEach(entry -> entry.wake().run());
  }

  private void refuseOnce(AtomicInteger refusals, Runnable task) {
    if (refusals.getAndDecrement() > 0) {
      throw new RejectedExecutionException("stopping");
    }
    scheduledWakes.add(task);
  }

  private void scheduleAlertJob(UUID alertId) throws SchedulerException {
    EventSubscription alert = new EventSubscription().withId(alertId).withPollInterval(30);
    scheduler.scheduleJob(
        JobBuilder.newJob(ConsumerJob.class).withIdentity(AlertJobs.jobKey(alertId)).build(),
        AlertJobs.trigger(alert));
  }

  private static JobKey caseVariantOf(UUID alertId) {
    return new JobKey(alertId.toString().toUpperCase(Locale.ROOT), AlertJobs.JOB_GROUP);
  }

  // The test's in-memory store holds the alert's job under its case variant, and the view the
  // wake reads it through answers for the canonical key as a case-insensitive store does.
  private Scheduler storeReadingWithoutCase(JobKey storedAs) throws SchedulerException {
    scheduler.deleteJob(AlertJobs.jobKey(storedAlertId.get()));
    scheduler.addJob(
        JobBuilder.newJob(ConsumerJob.class).withIdentity(storedAs).storeDurably().build(), false);
    Scheduler store = spy(scheduler);
    doAnswer(read -> scheduler.getJobDetail(storedAs))
        .when(store)
        .getJobDetail(AlertJobs.jobKey(storedAlertId.get()));
    return store;
  }

  // What the alert's wake looks like once its tick has fired it: no next fire time.
  private void wakeHasFired(Scheduler store) throws SchedulerException {
    doAnswer(read -> fired(scheduler.getTrigger(AlertJobs.wakeKey(storedAlertId.get()))))
        .when(store)
        .getTrigger(AlertJobs.wakeKey(storedAlertId.get()));
  }

  private static Trigger fired(Trigger stored) {
    OperableTrigger copy = (OperableTrigger) ((OperableTrigger) stored).clone();
    copy.setNextFireTime(null);
    return copy;
  }

  private static JobExecutionContext tickOf(JobKey job, Scheduler store) {
    JobExecutionContext tick = mock(JobExecutionContext.class);
    when(tick.getJobDetail())
        .thenReturn(JobBuilder.newJob(ConsumerJob.class).withIdentity(job).build());
    when(tick.getScheduler()).thenReturn(store);
    return tick;
  }

  private static Trigger timetableAnHourAway(UUID alertId) {
    return TriggerBuilder.newTrigger()
        .withIdentity(AlertJobs.triggerKey(alertId))
        .forJob(AlertJobs.jobKey(alertId))
        .withSchedule(EventSubscriptionScheduler.pollerSchedule(30))
        .startAt(new Date(System.currentTimeMillis() + ONE_HOUR_MS))
        .build();
  }

  private static Trigger wakeAnHourAway(UUID alertId) {
    return TriggerBuilder.newTrigger()
        .withIdentity(AlertJobs.wakeKey(alertId))
        .forJob(AlertJobs.jobKey(alertId))
        .startAt(new Date(System.currentTimeMillis() + ONE_HOUR_MS))
        .build();
  }

  // The cache keeps the replaced alert; the stored row names whichever id is current.
  private EventSubscriptionRepository repositoryCaching(UUID replaced) {
    EventSubscriptionRepository alerts = mock(EventSubscriptionRepository.class);
    when(alerts.findByName(anyString(), eq(Include.NON_DELETED), eq(true)))
        .thenReturn(new EventSubscription().withId(replaced));
    when(alerts.findByNameOrNull(anyString(), eq(Include.NON_DELETED)))
        .thenReturn(new EventSubscription().withId(replaced));
    when(alerts.findByName(anyString(), eq(Include.NON_DELETED), eq(false)))
        .thenAnswer(read -> new EventSubscription().withId(storedAlertId.get()));
    return alerts;
  }

  private static EventSubscription seed() throws IOException {
    try (InputStream json = AlertWakeTest.class.getClassLoader().getResourceAsStream(SEED)) {
      return JsonUtils.readValue(
              new String(json.readAllBytes(), StandardCharsets.UTF_8), EventSubscription.class)
          .withId(UUID.randomUUID());
    }
  }

  private Scheduler runningScheduler(Job tick, Class<? extends Job> tickClass)
      throws SchedulerException {
    Scheduler running = standbyScheduler();
    running.setJobFactory((bundle, owner) -> tick);
    running.addJob(
        JobBuilder.newJob(tickClass)
            .withIdentity(AlertJobs.jobKey(storedAlertId.get()))
            .storeDurably()
            .build(),
        false);
    running.start();
    return running;
  }

  private Scheduler standbyScheduler() throws SchedulerException {
    Properties properties = new Properties();
    properties.put("org.quartz.scheduler.instanceName", "alert-wake-" + UUID.randomUUID());
    properties.put("org.quartz.scheduler.skipUpdateCheck", "true");
    properties.put("org.quartz.threadPool.class", "org.quartz.simpl.SimpleThreadPool");
    properties.put("org.quartz.threadPool.threadCount", "2");
    properties.put("org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore");
    StdSchedulerFactory factory = new StdSchedulerFactory();
    factory.initialize(properties);
    Scheduler created = factory.getScheduler();
    schedulers.add(created);
    return created;
  }

  /** A tick that holds its first run until released, as a slow destination does. */
  @DisallowConcurrentExecution
  public static final class SlowTick implements Job {
    private final AtomicInteger runs = new AtomicInteger();
    private final CountDownLatch firstStarted = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch secondEnded = new CountDownLatch(1);

    @Override
    public void execute(JobExecutionContext context) {
      int run = runs.incrementAndGet();
      if (run == 1) {
        firstStarted.countDown();
        awaitRelease();
      } else {
        secondEnded.countDown();
      }
    }

    private void awaitRelease() {
      try {
        release.await(AWAIT_SECONDS, TimeUnit.SECONDS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  /**
   * A tick that stops for its budget the given number of times in a row, with an event written
   * during each, as a large backlog under steady writes does.
   */
  @DisallowConcurrentExecution
  public static final class BudgetStoppedTicks implements Job {
    private final UUID alertId;
    private final int stops;
    private final AtomicInteger runs = new AtomicInteger();
    private final AtomicInteger mostTriggers = new AtomicInteger();
    private final CountDownLatch lastEnded = new CountDownLatch(1);

    BudgetStoppedTicks(UUID alertId, int stops) {
      this.alertId = alertId;
      this.stops = stops;
    }

    @Override
    public void execute(JobExecutionContext context) throws JobExecutionException {
      int run = runs.incrementAndGet();
      try {
        stopForBudgetWhileWritten(context, run);
        mostTriggers.accumulateAndGet(
            context.getScheduler().getTriggersOfJob(context.getJobDetail().getKey()).size(),
            Math::max);
      } catch (SchedulerException e) {
        throw new JobExecutionException(e);
      }
      if (run == stops + 1) {
        lastEnded.countDown();
      }
    }

    private void stopForBudgetWhileWritten(JobExecutionContext context, int run)
        throws SchedulerException {
      if (run <= stops) {
        AlertJobs.wake(context.getScheduler(), alertId);
        AlertJobs.runAgainNow(context);
      }
    }
  }
}
