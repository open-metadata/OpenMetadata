package org.openmetadata.it.tests.alerts;

import java.time.Duration;
import java.util.Date;
import java.util.concurrent.Callable;
import org.awaitility.Awaitility;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.service.events.consumer.ConsumerJob;
import org.openmetadata.service.events.consumer.schedule.AlertJobs;
import org.openmetadata.service.util.DIContainer;
import org.quartz.JobDetail;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.TriggerBuilder;
import org.quartz.impl.JobExecutionContextImpl;
import org.quartz.spi.OperableTrigger;
import org.quartz.spi.TriggerFiredBundle;

/**
 * Runs one tick of an alert's own job on the calling thread, against the real database and job
 * store, without Quartz deciding when. That keeps a test's output independent of scheduling, and
 * it is how a second node is simulated.
 */
final class DirectTick {

  private DirectTick() {}

  static void run(EventSubscription alert) {
    Scheduler scheduler = AlertFixtures.scheduler();
    run(alert, jobOf(scheduler, alert));
  }

  /**
   * Ticks until the alert has read past {@code offset}. Other tests write change events all the
   * time, so the events a test wrote can be several batches, or an unfilled gap, away.
   */
  static void runUntilPast(EventSubscription alert, long offset) {
    runUntil(
        alert,
        "to read past offset " + offset,
        () -> AlertFixtures.offsetOf(alert.getId()) >= offset);
  }

  /** Ticks until the alert has read every change event stored so far. */
  static void catchUp(EventSubscription alert) {
    runUntilPast(alert, AlertFixtures.latestOffset());
  }

  /** Ticks, one batch at a time, until {@code done} holds. */
  static void runUntil(EventSubscription alert, String what, Callable<Boolean> done) {
    Awaitility.await(alert.getName() + " " + what)
        .pollInSameThread()
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(90))
        .until(
            () -> {
              run(alert);
              return done.call();
            });
  }

  /** With a job read earlier, for a tick that fires after its alert was disabled or deleted. */
  static void run(EventSubscription alert, JobDetail jobDetail) {
    Scheduler scheduler = AlertFixtures.scheduler();
    ConsumerJob job = new ConsumerJob(new DIContainer());
    try {
      job.execute(new JobExecutionContextImpl(scheduler, firedNow(jobDetail), job));
    } catch (JobExecutionException refused) {
      throw new IllegalStateException("The tick refused job " + jobDetail.getKey(), refused);
    }
  }

  private static JobDetail jobOf(Scheduler scheduler, EventSubscription alert) {
    JobKey jobKey = new JobKey(alert.getId().toString(), AlertJobs.JOB_GROUP);
    try {
      return scheduler.getJobDetail(jobKey);
    } catch (SchedulerException e) {
      throw new IllegalStateException("No job for alert " + alert.getName(), e);
    }
  }

  private static TriggerFiredBundle firedNow(JobDetail jobDetail) {
    OperableTrigger trigger =
        (OperableTrigger)
            TriggerBuilder.newTrigger()
                .withIdentity("direct-" + jobDetail.getKey().getName())
                .forJob(jobDetail)
                .startNow()
                .build();
    Date now = new Date();
    return new TriggerFiredBundle(jobDetail, trigger, null, false, now, now, null, null);
  }
}
