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
import java.util.concurrent.CompletableFuture;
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
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.workflows.WorkflowInstance.WorkflowStatus;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.FollowUps;
import org.openmetadata.service.governance.workflows.RunEnd;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowUnit;
import org.openmetadata.service.jdbi3.UnitOfWork;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;

/**
 * A follow-up is a Flowable job written in the unit's transaction: it commits or rolls back with
 * the unit, runs after the commit in a unit of its own, and is kept as a dead-letter job once it
 * runs out of retries. A run ended because of a write elsewhere is ended by one.
 */
@ExtendWith(TestNamespaceExtension.class)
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

  /**
   * The run's end commits as a job with the unit that asks for it, so it is not lost when the job
   * runs only later, as after a server stop between the commit and the job: here the job waits on
   * the term's workflow lock, held by another unit, until that unit ends.
   */
  @Test
  void aRunEndedByAFollowUpEndsOnceTheUnitCommitsEvenWhenItsJobRunsLater(TestNamespace ns)
      throws Exception {
    Approval approval = termAwaitingApproval(ns);
    CountDownLatch held = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CompletableFuture<Void> holder =
        CompletableFuture.runAsync(
            () ->
                UnitOfWork.run(
                    () -> {
                      WorkflowUnit.lockSubject(approval.term().getEntityReference());
                      held.countDown();
                      awaitRelease(release);
                      return null;
                    }));
    try {
      assertTrue(held.await(1, TimeUnit.MINUTES), "the term's workflow lock is held");
      UnitOfWork.run(() -> endRun(approval));

      assertEquals(1, jobsEnding(approval).size(), "the end is a committed job");
      assertEquals(WorkflowStatus.RUNNING, runStatus(approval), "its job has not run yet");
    } finally {
      release.countDown();
      holder.get(1, TimeUnit.MINUTES);
    }

    await("the run is superseded")
        .atMost(RETRIES_SPENT)
        .until(() -> runStatus(approval) == WorkflowStatus.SUPERSEDED);
    await("its processes end")
        .atMost(Duration.ofSeconds(30))
        .until(() -> processesOf(approval) == 0);
    assertEquals(TaskEntityStatus.Cancelled, taskStatus(approval), "its open task is closed");
  }

  @Test
  void aRunEndWrittenInAUnitThatRollsBackLeavesTheRunRunning(TestNamespace ns) {
    Approval approval = termAwaitingApproval(ns);

    assertThrows(
        IllegalStateException.class,
        () ->
            UnitOfWork.run(
                () -> {
                  endRun(approval);
                  throw new IllegalStateException("Roll the unit back");
                }));

    assertTrue(jobsEnding(approval).isEmpty(), "the end rolled back with the unit");
    assertEquals(WorkflowStatus.RUNNING, runStatus(approval));
    assertEquals(TaskEntityStatus.Open, taskStatus(approval));
  }

  private record Approval(GlossaryTerm term, Task task, String workflowName) {}

  private static Approval termAwaitingApproval(TestNamespace ns) {
    String reviewerName = ns.shortPrefix("reviewer");
    User reviewer =
        ns.trackRoot(
            Entity.USER,
            SdkClients.adminClient()
                .users()
                .create(
                    new CreateUser()
                        .withName(reviewerName)
                        .withEmail(reviewerName + "@openmetadata.org")));
    Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            SdkClients.adminClient()
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(ns.shortPrefix("followUp"))
                        .withDescription("Glossary whose terms need approval")
                        .withReviewers(List.of(reviewer.getEntityReference()))));
    GlossaryTerm term =
        SdkClients.adminClient()
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("ended_by_a_follow_up")
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("A term that needs approval"));
    Task task = ChangeRequestITSupport.awaitOpenApprovalTask(term.getFullyQualifiedName());
    String workflowName =
        SdkClients.adminClient()
            .workflowDefinitions()
            .get(task.getWorkflowDefinitionId().toString())
            .getName();
    return new Approval(term, task, workflowName);
  }

  private static Void endRun(Approval approval) {
    FollowUps.endRun(
        approval.task().getWorkflowInstanceId(), approval.workflowName(), RunEnd.SUPERSEDED);
    return null;
  }

  private static WorkflowStatus runStatus(Approval approval) {
    return ((WorkflowInstanceRepository)
            Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE))
        .getById(approval.task().getWorkflowInstanceId())
        .getStatus();
  }

  private static long processesOf(Approval approval) {
    return WorkflowHandler.getInstance()
        .getRuntimeService()
        .createProcessInstanceQuery()
        .processInstanceBusinessKey(approval.task().getWorkflowInstanceId().toString())
        .count();
  }

  private static TaskEntityStatus taskStatus(Approval approval) {
    return SdkClients.adminClient().tasks().get(approval.task().getId().toString()).getStatus();
  }

  private static List<Job> jobsEnding(Approval approval) {
    String runId = approval.task().getWorkflowInstanceId().toString();
    return managementService().createJobQuery().list().stream()
        .filter(job -> String.valueOf(job.getJobHandlerConfiguration()).contains(runId))
        .toList();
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
