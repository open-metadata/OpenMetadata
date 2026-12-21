/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.tests;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.flowable.engine.ManagementService;
import org.flowable.job.api.Job;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.service.governance.workflows.FollowUps;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.UnitOfWork;

/**
 * A follow-up is a Flowable job written in the unit's transaction: it commits or rolls back with
 * the unit, runs after the commit in a unit of its own, and is kept as a dead-letter job once it
 * runs out of retries.
 */
class WorkflowFollowUpIT {
  private static final Duration RETRIES_SPENT = Duration.ofMinutes(2);

  private final String type = "followUpIT_" + UUID.randomUUID();
  private final String configuration = UUID.randomUUID().toString();
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  @BeforeAll
  static void startServer() {
    SdkClients.adminClient();
  }

  @BeforeEach
  void requireEmbeddedServer() {
    assumeFalse(OssTestServer.isExternalMode(), "Writes engine jobs in the server's JVM");
    Metrics.addRegistry(meters);
  }

  @AfterEach
  void forgetTheType() {
    FollowUps.unregister(type);
    Metrics.removeRegistry(meters);
  }

  // The job row is what survives a restart: it is committed before the follow-up has run.
  @Test
  void aFollowUpIsACommittedJobUntilItHasRunAfterTheUnit() throws InterruptedException {
    List<String> runs = new CopyOnWriteArrayList<>();
    CountDownLatch running = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    FollowUps.register(
        type,
        written -> {
          running.countDown();
          awaitRelease(release);
          runs.add(written);
        });

    try {
      UnitOfWork.run(
          () -> {
            FollowUps.write(type, configuration);
            assertEquals(1, running.getCount(), "nothing runs before the commit");
            return null;
          });

      assertTrue(running.await(1, TimeUnit.MINUTES), "the follow-up runs after the commit");
      assertEquals(1, followUpJobs().size(), "its job stays committed while it runs");
    } finally {
      release.countDown();
    }

    await("the follow-up finishes").atMost(Duration.ofSeconds(30)).until(() -> !runs.isEmpty());
    assertEquals(List.of(configuration), runs);
    await("its job is gone").atMost(Duration.ofSeconds(30)).until(() -> followUpJobs().isEmpty());
  }

  @Test
  void aFollowUpWrittenInAUnitThatRollsBackNeverRuns() {
    FollowUps.register(type, ignored -> {});

    assertThrows(
        IllegalStateException.class,
        () ->
            UnitOfWork.run(
                () -> {
                  FollowUps.write(type, configuration);
                  throw new IllegalStateException("Roll the unit back");
                }));

    assertTrue(followUpJobs().isEmpty(), "the follow-up rolled back with the unit");
  }

  @Test
  void aFollowUpThatKeepsFailingBecomesADeadLetterJob() {
    AtomicInteger attempts = new AtomicInteger();
    FollowUps.register(
        type,
        ignored -> {
          attempts.incrementAndGet();
          throw new IllegalStateException("Refused follow-up");
        });

    UnitOfWork.run(() -> FollowUps.write(type, configuration));

    try {
      await("the follow-up runs out of retries")
          .atMost(RETRIES_SPENT)
          .until(() -> deadLetterJobs().size() == 1);
      assertEquals(3, attempts.get(), "Flowable runs a failing job three times");
      // Other tests may dead-letter follow-ups of their own at the same time.
      assertTrue(meters.counter(FollowUps.DEADLETTER).count() >= 1.0);
    } finally {
      deadLetterJobs().forEach(job -> managementService().deleteDeadLetterJob(job.getId()));
    }
  }

  private static void awaitRelease(CountDownLatch release) {
    try {
      release.await(1, TimeUnit.MINUTES);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private List<Job> followUpJobs() {
    return mine(managementService().createJobQuery().list());
  }

  private List<Job> deadLetterJobs() {
    return mine(managementService().createDeadLetterJobQuery().list());
  }

  // The configuration is unique to this test, so it alone picks out this test's follow-up.
  private List<Job> mine(List<Job> jobs) {
    return jobs.stream()
        .filter(job -> String.valueOf(job.getJobHandlerConfiguration()).contains(configuration))
        .toList();
  }

  private static ManagementService managementService() {
    return WorkflowHandler.getInstance().getManagementService();
  }
}
