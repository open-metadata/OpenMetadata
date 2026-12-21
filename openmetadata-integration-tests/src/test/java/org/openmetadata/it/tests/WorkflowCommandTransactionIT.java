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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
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
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.service.Entity;

/**
 * Every workflow command commits in the OpenMetadata transaction of the call that runs it. A
 * glossary term's approval is the subject here: faults are injected into the resolution's own
 * statements, and what the engine wrote must commit or roll back with them.
 */
@ExtendWith(TestNamespaceExtension.class)
public class WorkflowCommandTransactionIT {
  private static final Duration TIMEOUT = Duration.ofMinutes(3);
  private static final Duration POLL = Duration.ofSeconds(2);
  private static final String TERM_WRITE = "update glossary_term_entity";

  private record Approval(GlossaryTerm term, Task task, OpenMetadataClient reviewer) {}

  /** A REST call whose HTTP status is the outcome. */
  @FunctionalInterface
  private interface Call {
    void run() throws Exception;
  }

  @BeforeEach
  void requireEmbeddedServer() {
    assumeFalse(OssTestServer.isExternalMode(), "Decorates SQL in the server's JVM");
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

  private static int statusOf(Call call) throws Exception {
    int status = 200;
    try {
      call.run();
    } catch (OpenMetadataException refused) {
      status = refused.getStatusCode();
    }
    return status;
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
        SdkClients.createClient(reviewer.getName(), reviewer.getEmail(), new String[] {}));
  }

  private static User createReviewer(TestNamespace ns) {
    String name = ns.shortPrefix("reviewer");
    CreateUser request = new CreateUser().withName(name).withEmail(name + "@openmetadata.org");
    return ns.trackRoot(Entity.USER, SdkClients.adminClient().users().create(request));
  }

  private static void approveAs(OpenMetadataClient client, Task task) {
    ChangeRequestITSupport.resolveAs(client, task, "approve", TaskResolutionType.Approved, null);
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
