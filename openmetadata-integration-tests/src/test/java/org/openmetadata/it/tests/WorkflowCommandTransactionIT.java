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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SqlFailureProbe;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.tasks.TaskWorkflowHandler;

/**
 * Every workflow command commits in the OpenMetadata transaction of the call that runs it, with the
 * task's subject and the task locked first. A glossary term's approval is the subject here: racing
 * calls are parked behind a resolution in progress, then released together, and faults are
 * injected into the resolution's own statements, so what the engine wrote must commit or roll back
 * with them.
 */
@ExtendWith(TestNamespaceExtension.class)
public class WorkflowCommandTransactionIT {
  private static final Duration TIMEOUT = Duration.ofMinutes(3);
  private static final Duration POLL = Duration.ofSeconds(2);
  private static final Set<Integer> REFUSED = Set.of(400, 409);
  private static final String TERM_WRITE = "update glossary_term_entity";
  private static final String TASK_WRITE = "update task_entity";

  private record Approval(
      GlossaryTerm term, Task task, OpenMetadataClient reviewer, String reviewerName) {}

  /** A REST call whose HTTP status is the outcome. */
  @FunctionalInterface
  private interface Call {
    void run() throws Exception;
  }

  @BeforeEach
  void requireEmbeddedServer() {
    assumeFalse(OssTestServer.isExternalMode(), "Locks rows and decorates SQL in the server's JVM");
  }

  @Test
  void anApproveRacingANewerRunsSupersedeEndsWithOneOutcome(TestNamespace ns) throws Exception {
    Approval approval = termAwaitingApproval(ns, "approve_vs_supersede");

    List<Integer> statuses =
        raceBehindAResolution(
            approval.task(),
            () -> approveAs(approval.reviewer(), approval.task()),
            () -> editDescription(approval.term()),
            false);

    assertEquals(200, statuses.get(1), "the edit");
    assertDecidedAsTheApproveSays(approval, statuses.getFirst());
    holdAtMostOneOpenTask(approval.term());
  }

  @Test
  void anApproveRacingAnAdminTerminateEndsWithOneOutcome(TestNamespace ns) throws Exception {
    Approval approval = termAwaitingApproval(ns, "approve_vs_terminate");

    List<Integer> statuses =
        raceBehindAResolution(
            approval.task(),
            () -> approveAs(approval.reviewer(), approval.task()),
            () -> terminate(approval.task()),
            true);

    assertTrue(statuses.get(1) < 500, "the terminate answered %d".formatted(statuses.get(1)));
    assertDecidedAsTheApproveSays(approval, statuses.getFirst());
  }

  @Test
  void aDeadlockOnTheTermWriteReplaysTheWholeResolution(TestNamespace ns) throws Exception {
    Approval approval = termAwaitingApproval(ns, "deadlocked_approve");

    try (SqlFailureProbe deadlock = termWriteFails(approval.term(), SqlFailureProbe.deadlock())) {
      assertEquals(200, statusOf(() -> approveAs(approval.reviewer(), approval.task())));
      assertTrue(deadlock.injected(), "the term write deadlocked once");
    }

    // The replay could complete the engine's user task again only because the first attempt's
    // completion rolled back with the term write.
    awaitTaskStatus(approval.task(), TaskEntityStatus.Approved);
    awaitTermStatus(approval.term(), EntityStatus.APPROVED);
    ChangeRequestITSupport.awaitWorkflowInstanceOf(
        approval.task(), WorkflowInstance.WorkflowStatus.FINISHED);
  }

  // The probe fails the term write after it ran, so only the step's savepoint can undo it.
  @Test
  void aTermWriteTheStepCatchesLeavesNothingOfItAndTheRunTakesItsFailurePath(TestNamespace ns)
      throws Exception {
    Approval approval = termAwaitingApproval(ns, "failed_status_step");
    Double version = readTerm(approval.term()).getVersion();

    try (SqlFailureProbe failure =
        termWriteFails(
            approval.term(),
            () ->
                new RuntimeException(
                    "Injected failure after SQL write",
                    new SQLException("Constraint", "23000", 1062)))) {
      assertEquals(200, statusOf(() -> approveAs(approval.reviewer(), approval.task())));
      assertTrue(failure.injected(), "the term write failed");
    }

    ChangeRequestITSupport.awaitWorkflowInstanceOf(
        approval.task(), WorkflowInstance.WorkflowStatus.EXCEPTION);
    GlossaryTerm term = readTerm(approval.term());
    assertEquals(EntityStatus.IN_REVIEW, term.getEntityStatus());
    assertEquals(version, term.getVersion());
  }

  // The task row is written last, after the run has set the term's status. A failing term write
  // would not do: the step catches it and the run takes its failure path, as designed.
  @Test
  void aFailureAfterTheTermWriteSavesNothingOfTheResolution(TestNamespace ns) throws Exception {
    Approval approval = termAwaitingApproval(ns, "failed_approve");
    String taskId = approval.task().getId().toString();

    try (SqlFailureProbe failure =
        SqlFailureProbe.forRequests(
            Entity.getJdbi(),
            TASK_WRITE,
            () -> new IllegalStateException("Injected failure"),
            context -> String.valueOf(context.getBinding()).contains(taskId))) {
      int status = statusOf(() -> approveAs(approval.reviewer(), approval.task()));
      assertTrue(failure.injected(), "the task write failed");
      assertTrue(status >= 400, "the approve answered %d".formatted(status));
    }

    assertEquals(TaskEntityStatus.Open, readTask(approval.task()).getStatus());
    assertEquals(EntityStatus.IN_REVIEW, termStatus(approval.term()));
    // The engine's user task is still there to complete: its completion rolled back too.
    assertEquals(200, statusOf(() -> approveAs(approval.reviewer(), approval.task())));
    awaitTermStatus(approval.term(), EntityStatus.APPROVED);
  }

  // A plain edit never takes the workflow guard, so it is written while the approve holds it.
  @Test
  void anEditDuringAnApproveIsWrittenAtOnceAndLeavesTheApprovalDecided(TestNamespace ns)
      throws Exception {
    Approval approval = termAwaitingApproval(ns, "edited_while_approving");

    try (ExecutorService editor = Executors.newSingleThreadExecutor();
        ResolutionInProgress ignored =
            ResolutionInProgress.finishingWith(
                approval.task(), () -> approveAsReviewer(approval))) {
      assertEquals(
          200,
          editor
              .submit(() -> statusOf(() -> editDescription(approval.term())))
              .get(30, TimeUnit.SECONDS),
          "the edit");
    }

    Awaitility.await("the edit's approval close leaves the decided approval")
        .during(Duration.ofSeconds(10))
        .atMost(Duration.ofSeconds(15))
        .pollInterval(POLL)
        .until(() -> readTask(approval.task()).getStatus() == TaskEntityStatus.Approved);
  }

  /**
   * Both calls start behind a resolution in progress on the approval, then race once it ends. The
   * first, and the second when {@code secondWaits}, take the workflow guard and wait for it; a
   * plain edit does not, and the run it starts races instead.
   */
  private static List<Integer> raceBehindAResolution(
      Task task, Call first, Call second, boolean secondWaits) throws Exception {
    List<Future<Integer>> calls;
    try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
      try (ResolutionInProgress ignored = ResolutionInProgress.holding(task)) {
        calls =
            List.of(callers.submit(() -> statusOf(first)), callers.submit(() -> statusOf(second)));
        List<Future<Integer>> waiting = secondWaits ? calls : List.of(calls.getFirst());
        Awaitility.await("the calls that take the guard wait for the resolution in progress")
            .during(Duration.ofSeconds(2))
            .atMost(Duration.ofSeconds(5))
            .pollInterval(Duration.ofMillis(250))
            .until(() -> waiting.stream().noneMatch(Future::isDone));
      }
      return List.of(
          calls.getFirst().get(2, TimeUnit.MINUTES), calls.get(1).get(2, TimeUnit.MINUTES));
    }
  }

  private static int statusOf(Call call) throws Exception {
    int status = 200;
    try {
      call.run();
    } catch (OpenMetadataException refused) {
      status = refused.getStatusCode();
    }
    return status;
  }

  // An approve that answered 200 decided the approval; a refused one left it to the other call.
  private static void assertDecidedAsTheApproveSays(Approval approval, int approveStatus) {
    boolean approved = approveStatus == 200;
    assertTrue(
        approved || REFUSED.contains(approveStatus), "the approve answered " + approveStatus);
    awaitTaskStatus(
        approval.task(), approved ? TaskEntityStatus.Approved : TaskEntityStatus.Cancelled);
    if (!approved) {
      assertNotEquals(EntityStatus.APPROVED, termStatus(approval.term()));
    }
  }

  private static void holdAtMostOneOpenTask(GlossaryTerm term) {
    Awaitility.await("at most one open task about %s".formatted(term.getName()))
        .during(Duration.ofSeconds(10))
        .atMost(Duration.ofSeconds(15))
        .pollInterval(POLL)
        .until(
            () ->
                ChangeRequestITSupport.listTasks(
                            ChangeRequestITSupport.openTaskFilters(term.getFullyQualifiedName()))
                        .size()
                    <= 1);
  }

  private static SqlFailureProbe termWriteFails(
      GlossaryTerm term, Supplier<RuntimeException> failure) {
    String termId = term.getId().toString();
    return SqlFailureProbe.forRequests(
        Entity.getJdbi(),
        TERM_WRITE,
        failure,
        context -> String.valueOf(context.getBinding()).contains(termId));
  }

  private static Approval termAwaitingApproval(TestNamespace ns, String name) {
    User reviewer = createReviewer(ns);
    Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            SdkClients.adminClient()
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(ns.shortPrefix("wftx"))
                        .withDescription("Glossary whose terms need approval")
                        .withReviewers(List.of(reviewer.getEntityReference()))));
    GlossaryTerm term =
        SdkClients.adminClient()
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName(name)
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("A term that needs approval"));
    return new Approval(
        term,
        ChangeRequestITSupport.awaitOpenApprovalTask(term.getFullyQualifiedName()),
        SdkClients.createClient(reviewer.getName(), reviewer.getEmail(), new String[] {}),
        reviewer.getName());
  }

  private static User createReviewer(TestNamespace ns) {
    String name = ns.shortPrefix("reviewer");
    CreateUser request = new CreateUser().withName(name).withEmail(name + "@openmetadata.org");
    return ns.trackRoot(Entity.USER, SdkClients.adminClient().users().create(request));
  }

  private static void approveAs(OpenMetadataClient client, Task task) {
    ChangeRequestITSupport.resolveAs(client, task, "approve", TaskResolutionType.Approved, null);
  }

  private static void approveAsReviewer(Approval approval) {
    TaskWorkflowHandler.getInstance()
        .resolveTask(
            approval.task(),
            "approve",
            TaskResolutionType.Approved,
            null,
            null,
            null,
            approval.reviewerName());
  }

  private static void editDescription(GlossaryTerm term) {
    SdkClients.adminClient()
        .glossaryTerms()
        .patch(
            term.getId().toString(),
            JsonUtils.readTree(
                "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"edited while resolving\"}]"));
  }

  private static void terminate(Task task) throws Exception {
    int status =
        ChangeRequestITSupport.sendAsAdmin(
                "POST",
                "/v1/governance/workflowInstances/%s/terminate"
                    .formatted(task.getWorkflowInstanceId()),
                "application/json",
                "")
            .statusCode();
    if (status >= 300) {
      throw new OpenMetadataException("terminate answered " + status, status);
    }
  }

  private static void awaitTaskStatus(Task task, TaskEntityStatus expected) {
    Awaitility.await("task %s is %s".formatted(task.getId(), expected))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .until(() -> readTask(task).getStatus(), expected::equals);
  }

  private static void awaitTermStatus(GlossaryTerm term, EntityStatus expected) {
    Awaitility.await("%s is %s".formatted(term.getName(), expected))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(() -> termStatus(term), expected::equals);
  }

  private static Task readTask(Task task) {
    return SdkClients.adminClient().tasks().get(task.getId().toString());
  }

  private static EntityStatus termStatus(GlossaryTerm term) {
    return readTerm(term).getEntityStatus();
  }

  private static GlossaryTerm readTerm(GlossaryTerm term) {
    return SdkClients.adminClient().glossaryTerms().get(term.getId().toString());
  }
}
