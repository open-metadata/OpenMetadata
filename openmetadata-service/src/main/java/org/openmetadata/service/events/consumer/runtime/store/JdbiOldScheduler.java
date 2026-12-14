package org.openmetadata.service.events.consumer.runtime.store;

import java.time.Duration;
import java.util.List;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.service.events.consumer.runtime.port.OldScheduler;

/**
 * {@link OldScheduler} on the Quartz tables, by the scheduler name the previous release gave its
 * alert scheduler. The application scheduler shares those tables under its own name and is never
 * touched.
 */
public final class JdbiOldScheduler implements OldScheduler {
  static final String NAME = "OMEventSubScheduler";

  // Children before the triggers and jobs they reference.
  private static final List<String> TABLES =
      List.of(
          "QRTZ_FIRED_TRIGGERS",
          "QRTZ_SIMPLE_TRIGGERS",
          "QRTZ_CRON_TRIGGERS",
          "QRTZ_SIMPROP_TRIGGERS",
          "QRTZ_BLOB_TRIGGERS",
          "QRTZ_PAUSED_TRIGGER_GRPS",
          "QRTZ_TRIGGERS",
          "QRTZ_JOB_DETAILS",
          "QRTZ_CALENDARS",
          "QRTZ_SCHEDULER_STATE",
          "QRTZ_LOCKS");

  private final Jdbi jdbi;

  public JdbiOldScheduler(Jdbi jdbi) {
    this.jdbi = jdbi;
  }

  @Override
  public List<CheckIn> checkInsWithin(Duration age) {
    return jdbi
        .withExtension(ConsumerStoreDao.class, dao -> dao.checkInsOf(NAME, age.toMillis()))
        .stream()
        .map(row -> new CheckIn(row.server(), row.checkedInAt()))
        .toList();
  }

  @Override
  public int deleteLeftovers() {
    return jdbi.inTransaction(
        handle ->
            TABLES.stream()
                .mapToInt(
                    table ->
                        handle
                            .createUpdate("DELETE FROM " + table + " WHERE SCHED_NAME = :name")
                            .bind("name", NAME)
                            .execute())
                .sum());
  }
}
