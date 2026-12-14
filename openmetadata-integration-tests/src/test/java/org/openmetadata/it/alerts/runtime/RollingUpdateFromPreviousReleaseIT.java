package org.openmetadata.it.alerts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.bootstrap.ForkedServerNode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.tests.alerts.RecordingReceiver;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.SdkClients;

/**
 * A rolling update from the previous release, on a database of its own: a server of that release
 * sends an alert's events on Quartz, this release migrates the database while it still runs, and a
 * server of this release starts beside it. That server runs no turn of any consumer while the old
 * one checks in, and once the old one stops it sends what is left: every event reaches the
 * receiver exactly once.
 */
@Tag("multi-node")
class RollingUpdateFromPreviousReleaseIT {
  // The receiver's name in the alert: the old server's container maps it to the Docker host
  // gateway, the server of this release resolves it to this host's loopback.
  private static final String RECEIVER_HOST = "rolling-update-receiver";
  private static final Duration DELIVERY = Duration.ofMinutes(2);
  private static final String ALERT_SCHEDULER = "OMEventSubScheduler";
  private static final String APPS = "AppScheduler";
  private static final String RETIRED_BY_220 = "RdfInferenceApp";
  private static final List<String> QUARTZ_TABLES =
      List.of(
          "QRTZ_JOB_DETAILS",
          "QRTZ_TRIGGERS",
          "QRTZ_SIMPLE_TRIGGERS",
          "QRTZ_CRON_TRIGGERS",
          "QRTZ_FIRED_TRIGGERS",
          "QRTZ_SCHEDULER_STATE",
          "QRTZ_LOCKS");

  @Test
  void noTurnRunsBesideTheOldServerAndNothingIsSentTwice() throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver();
        ScratchDatabase.Named database = ScratchDatabase.open();
        OwnSearchAlias search = new OwnSearchAlias("rolling_update")) {
      String host = RECEIVER_HOST;
      PreviousReleaseServer.Setup setup =
          new PreviousReleaseServer.Setup(
              database,
              search.alias(),
              TestSuiteBootstrap.createApplicationConfigCopy()
                  .getFernetConfiguration()
                  .getFernetKey(),
              host);
      ForkedServerNode.Settings thisRelease =
          ForkedServerNode.Settings.DEFAULT
              .onDatabase(
                  new ForkedServerNode.Database(
                      database.url(), database.user(), database.password()))
              .withSearchAlias(search.alias())
              .resolving(RECEIVER_HOST, "127.0.0.1");
      List<UUID> written = new ArrayList<>();

      PreviousReleaseServer.migrate(setup);
      try (PreviousReleaseServer old = PreviousReleaseServer.start(setup)) {
        old.createAlert("rolling", "http://" + host + ":" + receiver.port() + "/rolling");
        written.add(old.createGlossary("before_the_update"));
        awaitDelivered(receiver, written, "the old server sends while it runs alone");

        ForkedServerNode.migrate(thisRelease);
        try (ForkedServerNode node = ForkedServerNode.start(thisRelease)) {
          written.add(old.createGlossary("during_the_update"));
          Awaitility.await("this release to see the old server check in")
              .atMost(Duration.ofMinutes(1))
              .until(() -> node.metric("consumer_old_scheduler_checkins_total") >= 2);
          assertEquals(0, turnsEnded(database), "no turn ran while the old server checked in");

          old.stop();
          written.add(
              PreviousReleaseServer.createGlossary(
                  node.apiBase(), SdkClients.getAdminToken(), "after_the_update"));
          awaitDelivered(receiver, written, "this release sends what is left");
          assertTrue(turnsEnded(database) > 0, "turns run once the old server stopped");
        }
      }

      Map<UUID, Long> sends = sendsOf(receiver, written);
      assertEquals(
          written.stream().collect(Collectors.toMap(Function.identity(), id -> 1L)),
          sends,
          "each glossary's creation sent exactly once");
    }
  }

  // The upgrade itself, on a database the previous release migrated and ran with an alert: the
  // migration deletes every row of the alert scheduler and leaves the application scheduler's.
  @Test
  void theUpgradeKeepsTheApplicationSchedulerAndDropsTheAlertScheduler() throws Exception {
    try (ScratchDatabase.Named database = ScratchDatabase.open();
        OwnSearchAlias search = new OwnSearchAlias("rolling_upgrade")) {
      String host = RECEIVER_HOST;
      PreviousReleaseServer.Setup setup =
          new PreviousReleaseServer.Setup(
              database,
              search.alias(),
              TestSuiteBootstrap.createApplicationConfigCopy()
                  .getFernetConfiguration()
                  .getFernetKey(),
              host);
      PreviousReleaseServer.migrate(setup);
      try (PreviousReleaseServer old = PreviousReleaseServer.start(setup)) {
        old.createAlert("upgrade", "http://" + host + ":9/unused");
        Awaitility.await("the old server to schedule its alert and its applications")
            .atMost(Duration.ofMinutes(1))
            .until(() -> jobsOf(database, ALERT_SCHEDULER) > 0 && jobsOf(database, APPS) > 0);
      }
      List<String> applications = applicationJobsKeptBy220(database);

      ForkedServerNode.migrate(
          ForkedServerNode.Settings.DEFAULT
              .onDatabase(
                  new ForkedServerNode.Database(
                      database.url(), database.user(), database.password()))
              .withSearchAlias(search.alias()));

      assertTrue(
          quartzRowsOf(database, ALERT_SCHEDULER).values().stream().allMatch(rows -> rows == 0),
          "no row of the alert scheduler is left");
      assertEquals(
          applications,
          applicationJobs(database),
          "the application scheduler keeps every job and trigger 2.2.0 does not retire");
    }
  }

  private static int jobsOf(ScratchDatabase.Named database, String scheduler) {
    return quartzRowsOf(database, scheduler).get("QRTZ_JOB_DETAILS");
  }

  // Each application job and trigger, by name, that 2.2.0 keeps: its post data script retires the
  // RDF inference app's job, which is not this test's subject.
  private static List<String> applicationJobsKeptBy220(ScratchDatabase.Named database) {
    return applicationJobs(database).stream().filter(job -> !job.contains(RETIRED_BY_220)).toList();
  }

  private static List<String> applicationJobs(ScratchDatabase.Named database) {
    return database
        .jdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT CONCAT(j.JOB_NAME, ' ', j.JOB_CLASS_NAME, ' ', t.TRIGGER_NAME)"
                            + " FROM QRTZ_JOB_DETAILS j JOIN QRTZ_TRIGGERS t"
                            + " ON t.SCHED_NAME = j.SCHED_NAME AND t.JOB_NAME = j.JOB_NAME"
                            + " AND t.JOB_GROUP = j.JOB_GROUP WHERE j.SCHED_NAME = :name"
                            + " ORDER BY 1")
                    .bind("name", APPS)
                    .mapTo(String.class)
                    .list());
  }

  private static Map<String, Integer> quartzRowsOf(
      ScratchDatabase.Named database, String scheduler) {
    Map<String, Integer> rows = new TreeMap<>();
    for (String table : QUARTZ_TABLES) {
      rows.put(
          table,
          database
              .jdbi()
              .withHandle(
                  handle ->
                      handle
                          .createQuery(
                              "SELECT COUNT(*) FROM " + table + " WHERE SCHED_NAME = :name")
                          .bind("name", scheduler)
                          .mapTo(Integer.class)
                          .one()));
    }
    return rows;
  }

  private static void awaitDelivered(RecordingReceiver receiver, List<UUID> written, String why) {
    Awaitility.await(why)
        .atMost(DELIVERY)
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> sendsOf(receiver, written).values().stream().allMatch(count -> count > 0));
  }

  // A send names the entity it is about; counted per entity, a repeat shows as a count above one.
  private static Map<UUID, Long> sendsOf(RecordingReceiver receiver, List<UUID> written) {
    return written.stream()
        .collect(
            Collectors.toMap(
                Function.identity(),
                id ->
                    receiver.received().stream()
                        .filter(send -> send.body().contains(id.toString()))
                        .count()));
  }

  private static int turnsEnded(ScratchDatabase.Named database) {
    return database
        .jdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT COUNT(*) FROM consumer_claim WHERE lastTurnEndedAt IS NOT NULL")
                    .mapTo(Integer.class)
                    .one());
  }
}
