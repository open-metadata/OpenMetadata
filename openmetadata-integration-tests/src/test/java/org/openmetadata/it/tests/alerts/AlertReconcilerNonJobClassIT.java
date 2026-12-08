package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import java.time.Duration;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.consumer.ConsumerJob;
import org.openmetadata.service.events.consumer.schedule.EventSubscriptionScheduler;
import org.quartz.JobKey;
import org.quartz.JobPersistenceException;

/**
 * A job whose class loads but is not a job, which stops the shared alert scheduler until the
 * reconciler replaces it. While its trigger is due the scheduler acquires no other trigger, so
 * every alert and the audit log of the server stop with it; that cannot be scoped to one test.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class AlertReconcilerNonJobClassIT {

  // A job naming a class that loads but is not a job cannot even be read, and while its trigger is
  // due the scheduler acquires nothing else: every alert and the audit log stop. The reconciler
  // replaces it, and the others carry on.
  @Test
  void jobWhoseClassIsNotAJobIsReplacedAndTheSchedulerCarriesOn(TestNamespace ns) throws Exception {
    EventSubscription broken = alert(ns, "class_not_a_job");
    EventSubscription other = alert(ns, "beside_class_not_a_job");
    QuietAlert.awaitScheduledTickIsOver(broken);
    QuietAlert.awaitScheduledTickIsOver(other);
    JobKey brokenJob = AlertFixtures.jobKey(broken.getId());
    AlertFixtures.updateJob("JOB_CLASS_NAME = 'java.lang.String'", broken.getId());
    AlertFixtures.updateTrigger("NEXT_FIRE_TIME = " + System.currentTimeMillis(), broken.getId());
    assertThrows(
        JobPersistenceException.class, () -> AlertFixtures.scheduler().getJobDetail(brokenJob));

    EventSubscriptionScheduler.getInstance().reconcileNow();

    assertEquals(
        ConsumerJob.class, AlertFixtures.scheduler().getJobDetail(brokenJob).getJobClass());
    long auditLogBefore = auditLogOffset();
    long otherBefore = AlertFixtures.offsetOf(other.getId());
    FixtureEvents.insert(FixtureEvents.tableEvents());
    AlertFixtures.scheduler().triggerJob(AlertFixtures.jobKey(other.getId()));
    Awaitility.await("the other alert and the audit log to read the new events")
        .atMost(Duration.ofSeconds(60))
        .until(
            () ->
                AlertFixtures.offsetOf(other.getId()) > otherBefore
                    && auditLogOffset() > auditLogBefore);
  }

  private static EventSubscription alert(TestNamespace ns, String name) {
    return AlertFixtures.tableAlert(
        ns, name, null, List.of(AlertFixtures.external(WEBHOOK, "http://localhost:9/unused")));
  }

  private static long auditLogOffset() {
    String stored = AlertFixtures.dao().getSubscriberExtension("AUDIT_LOG_CONSUMER", "offset");
    return stored == null ? 0L : JsonUtils.readTree(stored).get("currentOffset").asLong();
  }
}
