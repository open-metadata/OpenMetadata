package org.openmetadata.it.platform.migration.v220;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.stream.Collectors;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * The 2.2.0 data migration on a database a 2.1 server left with both of its Quartz schedulers'
 * rows, run twice as a retried upgrade meets it: every row of the alert scheduler goes, in an order
 * the tables' keys accept, and every row of the application scheduler stays.
 */
class AlertSchedulerRowsMigrationIT {
  private static final String ALERTS = "OMEventSubScheduler";
  private static final String APPS = "AppScheduler";
  private static final Map<String, Integer> ROWS_PER_SCHEDULER =
      Map.of(
          "QRTZ_JOB_DETAILS", 1,
          "QRTZ_TRIGGERS", 2,
          "QRTZ_SIMPLE_TRIGGERS", 1,
          "QRTZ_CRON_TRIGGERS", 1,
          "QRTZ_FIRED_TRIGGERS", 1,
          "QRTZ_PAUSED_TRIGGER_GRPS", 1,
          "QRTZ_SCHEDULER_STATE", 1,
          "QRTZ_LOCKS", 2);
  private static final Map<String, Integer> NO_ROWS =
      Map.of(
          "QRTZ_JOB_DETAILS", 0,
          "QRTZ_TRIGGERS", 0,
          "QRTZ_SIMPLE_TRIGGERS", 0,
          "QRTZ_CRON_TRIGGERS", 0,
          "QRTZ_FIRED_TRIGGERS", 0,
          "QRTZ_PAUSED_TRIGGER_GRPS", 0,
          "QRTZ_SCHEDULER_STATE", 0,
          "QRTZ_LOCKS", 0);

  @Test
  void onlyTheApplicationSchedulersQuartzRowsRemain() {
    ScratchDatabase.withDatabase(
        handle -> {
          boolean mysql = ScratchDatabase.dialect() == ConnectionType.MYSQL;
          PostDataScript.createTables(handle, mysql);
          seed(handle, ALERTS);
          seed(handle, APPS);

          PostDataScript.migrate(handle, mysql);
          PostDataScript.migrate(handle, mysql);

          assertEquals(NO_ROWS, rowsPerTable(handle, ALERTS), "rows of the alert scheduler");
          assertEquals(
              ROWS_PER_SCHEDULER, rowsPerTable(handle, APPS), "rows of the application scheduler");
        });
  }

  // What a running scheduler holds: a job with a repeating and a cron trigger, one of them firing,
  // a paused group, this server's check-in and the scheduler's locks.
  private static void seed(Handle handle, String scheduler) {
    handle.execute(
        "INSERT INTO QRTZ_JOB_DETAILS (SCHED_NAME, JOB_NAME, JOB_GROUP, JOB_CLASS_NAME,"
            + " IS_DURABLE, IS_NONCONCURRENT, IS_UPDATE_DATA, REQUESTS_RECOVERY)"
            + " VALUES (?, 'job', 'group', 'a.Job', '0', '1', '0', '0')",
        scheduler);
    for (String type : new String[] {"SIMPLE", "CRON"}) {
      handle.execute(
          "INSERT INTO QRTZ_TRIGGERS (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP, JOB_NAME,"
              + " JOB_GROUP, TRIGGER_STATE, TRIGGER_TYPE, START_TIME)"
              + " VALUES (?, ?, 'group', 'job', 'group', 'WAITING', ?, 1)",
          scheduler,
          type,
          type);
    }
    handle.execute(
        "INSERT INTO QRTZ_SIMPLE_TRIGGERS (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP, REPEAT_COUNT,"
            + " REPEAT_INTERVAL, TIMES_TRIGGERED) VALUES (?, 'SIMPLE', 'group', -1, 10000, 3)",
        scheduler);
    handle.execute(
        "INSERT INTO QRTZ_CRON_TRIGGERS (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP,"
            + " CRON_EXPRESSION) VALUES (?, 'CRON', 'group', '0 0 * * * ?')",
        scheduler);
    handle.execute(
        "INSERT INTO QRTZ_FIRED_TRIGGERS (SCHED_NAME, ENTRY_ID, TRIGGER_NAME, TRIGGER_GROUP,"
            + " INSTANCE_NAME, FIRED_TIME, SCHED_TIME, PRIORITY, STATE)"
            + " VALUES (?, 'entry', 'SIMPLE', 'group', 'server', 1, 1, 5, 'EXECUTING')",
        scheduler);
    handle.execute(
        "INSERT INTO QRTZ_PAUSED_TRIGGER_GRPS (SCHED_NAME, TRIGGER_GROUP) VALUES (?, 'paused')",
        scheduler);
    handle.execute(
        "INSERT INTO QRTZ_SCHEDULER_STATE (SCHED_NAME, INSTANCE_NAME, LAST_CHECKIN_TIME,"
            + " CHECKIN_INTERVAL) VALUES (?, 'server', 1, 7500)",
        scheduler);
    for (String lock : new String[] {"STATE_ACCESS", "TRIGGER_ACCESS"}) {
      handle.execute(
          "INSERT INTO QRTZ_LOCKS (SCHED_NAME, LOCK_NAME) VALUES (?, ?)", scheduler, lock);
    }
  }

  private static Map<String, Integer> rowsPerTable(Handle handle, String scheduler) {
    return ROWS_PER_SCHEDULER.keySet().stream()
        .collect(Collectors.toMap(table -> table, table -> rowsOf(handle, table, scheduler)));
  }

  private static int rowsOf(Handle handle, String table, String scheduler) {
    return handle
        .createQuery("SELECT COUNT(*) FROM " + table + " WHERE SCHED_NAME = :scheduler")
        .bind("scheduler", scheduler)
        .mapTo(Integer.class)
        .one();
  }
}
