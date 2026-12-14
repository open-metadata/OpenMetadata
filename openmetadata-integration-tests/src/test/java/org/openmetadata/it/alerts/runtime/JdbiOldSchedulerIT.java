package org.openmetadata.it.alerts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.List;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.MigrationScripts;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.service.events.consumer.runtime.port.OldScheduler.CheckIn;
import org.openmetadata.service.events.consumer.runtime.store.JdbiOldScheduler;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * The previous release's alert scheduler as the runtime sees it in the Quartz tables: only its own
 * check-ins count, judged young on the database's clock, and its leftovers are deleted without a
 * row of the application scheduler, which shares the tables.
 */
class JdbiOldSchedulerIT {
  private static final String ALERTS = "OMEventSubScheduler";
  private static final String APPS = "AppScheduler";

  @Test
  void onlyARecentCheckInOfTheAlertSchedulerCounts() {
    ScratchDatabase.withJdbi(
        jdbi -> {
          jdbi.useHandle(
              handle -> {
                MigrationScripts.createQuartzTables(handle, mysql());
                long now = System.currentTimeMillis();
                checkIn(handle, ALERTS, "running-old-server", now);
                checkIn(handle, ALERTS, "stopped-old-server", now - 120_000);
                checkIn(handle, APPS, "any-server", now);
              });

          List<CheckIn> young = new JdbiOldScheduler(jdbi).checkInsWithin(Duration.ofSeconds(15));

          assertEquals(List.of("running-old-server"), young.stream().map(CheckIn::server).toList());
        });
  }

  @Test
  void leftoversOfTheAlertSchedulerGoAndTheApplicationSchedulersStay() {
    ScratchDatabase.withJdbi(
        jdbi -> {
          jdbi.useHandle(
              handle -> {
                MigrationScripts.createQuartzTables(handle, mysql());
                seed(handle, ALERTS);
                seed(handle, APPS);
              });

          int deleted = new JdbiOldScheduler(jdbi).deleteLeftovers();

          assertEquals(5, deleted, "job, trigger, its repeat, check-in and lock");
          jdbi.useHandle(
              handle -> {
                assertEquals(0, rowsOf(handle, ALERTS));
                assertEquals(5, rowsOf(handle, APPS));
              });
          assertEquals(
              0, new JdbiOldScheduler(jdbi).deleteLeftovers(), "a second sweep finds none");
        });
  }

  private static boolean mysql() {
    return ScratchDatabase.dialect() == ConnectionType.MYSQL;
  }

  private static void checkIn(Handle handle, String scheduler, String server, long at) {
    handle.execute(
        "INSERT INTO QRTZ_SCHEDULER_STATE (SCHED_NAME, INSTANCE_NAME, LAST_CHECKIN_TIME,"
            + " CHECKIN_INTERVAL) VALUES (?, ?, ?, 7500)",
        scheduler,
        server,
        at);
  }

  private static void seed(Handle handle, String scheduler) {
    handle.execute(
        "INSERT INTO QRTZ_JOB_DETAILS (SCHED_NAME, JOB_NAME, JOB_GROUP, JOB_CLASS_NAME,"
            + " IS_DURABLE, IS_NONCONCURRENT, IS_UPDATE_DATA, REQUESTS_RECOVERY)"
            + " VALUES (?, 'job', 'group', 'a.Job', '0', '1', '0', '0')",
        scheduler);
    handle.execute(
        "INSERT INTO QRTZ_TRIGGERS (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP, JOB_NAME,"
            + " JOB_GROUP, TRIGGER_STATE, TRIGGER_TYPE, START_TIME)"
            + " VALUES (?, 'trigger', 'group', 'job', 'group', 'WAITING', 'SIMPLE', 1)",
        scheduler);
    handle.execute(
        "INSERT INTO QRTZ_SIMPLE_TRIGGERS (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP, REPEAT_COUNT,"
            + " REPEAT_INTERVAL, TIMES_TRIGGERED) VALUES (?, 'trigger', 'group', -1, 10000, 3)",
        scheduler);
    checkIn(handle, scheduler, "server", 1);
    handle.execute(
        "INSERT INTO QRTZ_LOCKS (SCHED_NAME, LOCK_NAME) VALUES (?, 'TRIGGER_ACCESS')", scheduler);
  }

  private static int rowsOf(Handle handle, String scheduler) {
    int rows = 0;
    for (String table :
        new String[] {
          "QRTZ_JOB_DETAILS",
          "QRTZ_TRIGGERS",
          "QRTZ_SIMPLE_TRIGGERS",
          "QRTZ_SCHEDULER_STATE",
          "QRTZ_LOCKS"
        }) {
      rows +=
          handle
              .createQuery("SELECT COUNT(*) FROM " + table + " WHERE SCHED_NAME = :scheduler")
              .bind("scheduler", scheduler)
              .mapTo(Integer.class)
              .one();
    }
    return rows;
  }
}
