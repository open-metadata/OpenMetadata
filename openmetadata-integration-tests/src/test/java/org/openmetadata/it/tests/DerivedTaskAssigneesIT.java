/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.MoveGlossaryTermRequest;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.DescriptionUpdatePayload;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.inheritance.InheritedFields;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.tasks.DatabaseTaskLocks;
import org.openmetadata.service.tasks.TaskLocks;
import org.openmetadata.service.tasks.TaskResolutionScope;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * An open task whose assignees were derived from an entity follows that entity's owners and
 * reviewers when they change, including a change it inherits from a parent; a task whose assignees
 * a person picked does not (ADR:2026-12-09-derived-task-assignees-follow-the-entity).
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
public class DerivedTaskAssigneesIT {
  private static final Duration TIMEOUT = Duration.ofMinutes(3);
  private static final Duration POLL = Duration.ofMillis(250);
  // GenericBackgroundWorker wakes on enqueue instead of sleeping 10s, so 5s is ample to observe
  // any unintended refresh while HOLD_AT_MOST preserves the full 10s of slack for slow CI polls.
  private static final Duration HOLD = Duration.ofSeconds(5);
  private static final Duration HOLD_AT_MOST = HOLD.plus(Duration.ofSeconds(10));
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String REVIEWERS_RULE =
      "{\"addReviewers\": true, \"addOwners\": false, \"candidates\": []}";
  private static final String OWNERS_RULE =
      "{\"addReviewers\": false, \"addOwners\": true, \"candidates\": []}";

  private static SharedEntities shared() {
    return SharedEntities.get();
  }

  @Test
  void glossaryReviewerChange_movesOpenApprovalsOfTermsAndSubTerms(TestNamespace ns)
      throws Exception {
    User first = shared().USER1;
    User second = shared().USER2;
    Glossary glossary = createGlossary(ns, first);
    GlossaryTerm term = createTerm(glossary, null, "term", List.of(), List.of());
    GlossaryTerm subTerm = createTerm(glossary, term, "sub_term", List.of(), List.of());
    HeldEdit termEdit = holdTermEdit(ns, term, Set.of(first.getId()));
    HeldEdit subTermEdit = holdTermEdit(ns, subTerm, Set.of(first.getId()));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(second));

    assertEquals(termEdit.task().getId(), awaitHeld(termEdit, Set.of(second.getId())).getId());
    assertEquals(
        subTermEdit.task().getId(), awaitHeld(subTermEdit, Set.of(second.getId())).getId());

    // A second change only follows when the first one moved the step too, not just the task row.
    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER3));
    assertEquals(
        termEdit.task().getId(), awaitHeld(termEdit, Set.of(shared().USER3.getId())).getId());
    ChangeRequestITSupport.resolveAs(
        SdkClients.user3Client(), termEdit.task(), "approve", TaskResolutionType.Approved, null);
    awaitDescription(term, termEdit.description());
  }

  @Test
  void glossaryReviewerChange_restartsTheApprovalOfAWorkflowListeningToUpdates(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "restarted", List.of(), List.of());
    Task first = awaitOpenTask(term.getFullyQualifiedName(), Set.of(shared().USER1.getId()));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER2));

    // The seeded approval listens to updates, so it starts again for the term and its new run
    // asks the new reviewer; the old task closes with the assignees it had.
    Task restarted = awaitOpenTask(term.getFullyQualifiedName(), Set.of(shared().USER2.getId()));
    assertNotEquals(first.getId(), restarted.getId());
    Awaitility.await("the replaced approval is closed")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .until(() -> readTask(first.getId()).getStatus() != TaskEntityStatus.Open);
    assertEquals(Set.of(shared().USER1.getId()), ids(readTask(first.getId()).getAssignees()));
    assertEquals(EntityStatus.IN_REVIEW, termStatus(term.getId()));
  }

  @Test
  void glossaryReviewerChange_leavesAnApprovalBeingResolvedToItsReviewer(TestNamespace ns)
      throws Exception {
    requireEmbeddedServer();
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm held = createTerm(glossary, null, "being_resolved", List.of(), List.of());
    GlossaryTerm control = createTerm(glossary, null, "restarted", List.of(), List.of());
    Set<UUID> firstReviewer = Set.of(shared().USER1.getId());
    Task approval = awaitOpenTask(held.getFullyQualifiedName(), firstReviewer);
    Task controlApproval = awaitOpenTask(control.getFullyQualifiedName(), firstReviewer);
    Set<UUID> bothReviewers = Set.of(shared().USER1.getId(), shared().USER2.getId());

    // The server runs in this JVM, so holding the scope stands for the reviewer's resolve still in
    // progress when the parent's change restarts the term's approval.
    try (TaskResolutionScope ignored = TaskResolutionScope.open(approval.getId())) {
      replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER1, shared().USER2));

      Task restarted = awaitOpenTask(control.getFullyQualifiedName(), bothReviewers);
      assertNotEquals(controlApproval.getId(), restarted.getId());
      holdOnlyReviewTask(
          held.getFullyQualifiedName(), approval.getWorkflowDefinitionId(), approval.getId());
    }

    ChangeRequestITSupport.resolveAs(
        SdkClients.user1Client(), approval, "approve", TaskResolutionType.Approved, null);
    awaitTermStatus(held, EntityStatus.APPROVED);
    assertEquals(TaskEntityStatus.Approved, readTask(approval.getId()).getStatus());
    holdNoReviewTask(held.getFullyQualifiedName(), approval.getWorkflowDefinitionId());
  }

  @Test
  void termEdit_supersedesAnApprovalOnlyAfterTheResolutionInProgressEnds(TestNamespace ns)
      throws Exception {
    requireEmbeddedServer();
    // The server runs in this JVM, so holding the scope stands for a reviewer's resolve still in
    // progress on this server when the edit starts the term's approval again.
    editSupersedesTheApprovalOnlyOnceItsResolutionEnds(
        ns, "edited_while_resolving", approval -> TaskResolutionScope.open(approval.getId()));
  }

  @Test
  void termEdit_supersedesAnApprovalAnotherServerResolvesOnlyAfterThatResolutionEnds(
      TestNamespace ns) throws Exception {
    requireEmbeddedServer();
    editSupersedesTheApprovalOnlyOnceItsResolutionEnds(
        ns, "edited_while_resolving_elsewhere", DerivedTaskAssigneesIT::anotherServerHolds);
  }

  @Test
  void resolve_waitsForAnotherServerSupersedingTheApprovalAndIsRefusedOnceItIsCancelled(
      TestNamespace ns) throws Exception {
    requireEmbeddedServer();
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "superseded_elsewhere", List.of(), List.of());
    Task approval = awaitOpenTask(term.getFullyQualifiedName(), Set.of(shared().USER1.getId()));
    TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);

    CompletableFuture<Void> resolve;
    try (AutoCloseable ignored = anotherServerHolds(approval)) {
      resolve =
          CompletableFuture.runAsync(
              () ->
                  ChangeRequestITSupport.resolveAs(
                      SdkClients.user1Client(),
                      approval,
                      "approve",
                      TaskResolutionType.Approved,
                      null));
      Awaitility.await("the resolve waits for the other server's supersede")
          .during(Duration.ofSeconds(5))
          .atMost(Duration.ofSeconds(10))
          .pollInterval(Duration.ofMillis(500))
          .until(() -> !resolve.isDone());
      // What the other server's supersede does while it holds the lock: close the task, end its
      // run.
      tasks.closeTask(tasks.findCommittedTask(approval.getId()), "admin", "Superseded");
      WorkflowHandler.getInstance().terminateTaskProcessInstance(approval.getId(), "Superseded");
    }

    // Refused either way: 409 once it held the lock and read the task again, 400 if the request
    // only read the task after the other server cancelled it.
    ExecutionException refused =
        assertThrows(ExecutionException.class, () -> resolve.get(1, TimeUnit.MINUTES));
    OpenMetadataException error = assertInstanceOf(OpenMetadataException.class, refused.getCause());
    assertTrue(Set.of(400, 409).contains(error.getStatusCode()), error.getMessage());
    assertEquals(TaskEntityStatus.Cancelled, readTask(approval.getId()).getStatus());
    assertNotEquals(EntityStatus.APPROVED, termStatus(term.getId()));
  }

  @Test
  void close_waitsForAReviewerResolvingTheTaskAndIsRefusedOnceTheyApprove(TestNamespace ns)
      throws Exception {
    requireEmbeddedServer();
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "closed_while_approved", List.of(), List.of());
    Task approval = awaitOpenTask(term.getFullyQualifiedName(), Set.of(shared().USER1.getId()));

    CompletableFuture<Task> close;
    // The reviewer's approve joins this resolution, so the close waits for both to end.
    try (TaskResolutionScope ignored = TaskResolutionScope.open(approval.getId())) {
      close =
          CompletableFuture.supplyAsync(
              () -> SdkClients.adminClient().tasks().close(approval.getId().toString()));
      Awaitility.await("the close waits for the resolution in progress")
          .during(Duration.ofSeconds(3))
          .atMost(Duration.ofSeconds(10))
          .pollInterval(Duration.ofMillis(500))
          .until(() -> !close.isDone());
      ChangeRequestITSupport.resolveAs(
          SdkClients.user1Client(), approval, "approve", TaskResolutionType.Approved, null);
    }

    ExecutionException refused =
        assertThrows(ExecutionException.class, () -> close.get(1, TimeUnit.MINUTES));
    OpenMetadataException error = assertInstanceOf(OpenMetadataException.class, refused.getCause());
    assertEquals(409, error.getStatusCode(), error.getMessage());
    assertEquals(TaskEntityStatus.Approved, readTask(approval.getId()).getStatus());
    awaitTermStatus(term, EntityStatus.APPROVED);
  }

  @Test
  void terminate_isRefusedWhileAnotherServerResolvesTheRunsApprovalAndEndsItOnceThatEnds(
      TestNamespace ns) throws Exception {
    requireEmbeddedServer();
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "terminated_in_review", List.of(), List.of());
    Task approval = awaitOpenTask(term.getFullyQualifiedName(), Set.of(shared().USER1.getId()));
    Awaitility.await("Flowable user task links to %s".formatted(approval.getId()))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(() -> WorkflowHandler.getInstance().getTaskNode(approval.getId()) != null);
    String workflowInstanceId = approval.getWorkflowInstanceId().toString();

    try (AutoCloseable ignored = anotherServerHolds(approval)) {
      HttpResponse<String> refused = terminate(workflowInstanceId);
      assertEquals(409, refused.statusCode(), refused.body());
    }
    assertEquals(TaskEntityStatus.Open, readTask(approval.getId()).getStatus());

    HttpResponse<String> terminated = terminate(workflowInstanceId);
    assertEquals(200, terminated.statusCode(), terminated.body());
    assertEquals(TaskEntityStatus.Cancelled, readTask(approval.getId()).getStatus());
  }

  @Test
  void glossaryReviewerChanges_leaveApprovedAndRejectedTermsAsTheyWere(TestNamespace ns)
      throws Exception {
    User first = shared().USER1;
    Glossary glossary = createGlossary(ns, first);
    GlossaryTerm approved = createTerm(glossary, null, "decided_approved", List.of(), List.of());
    GlossaryTerm rejected = createTerm(glossary, null, "decided_rejected", List.of(), List.of());
    GlossaryTerm open = createTerm(glossary, null, "in_review", List.of(), List.of());
    ChangeRequestITSupport.resolveAs(
        SdkClients.user1Client(),
        awaitOpenTask(approved.getFullyQualifiedName(), Set.of(first.getId())),
        "approve",
        TaskResolutionType.Approved,
        null);
    ChangeRequestITSupport.resolveAs(
        SdkClients.user1Client(),
        awaitOpenTask(rejected.getFullyQualifiedName(), Set.of(first.getId())),
        "reject",
        TaskResolutionType.Rejected,
        null);
    awaitOpenTask(open.getFullyQualifiedName(), Set.of(first.getId()));
    awaitTermStatus(approved, EntityStatus.APPROVED);
    awaitTermStatus(rejected, EntityStatus.REJECTED);

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER2));

    // The term still in review follows the new reviewer; the decided ones are not reopened.
    awaitOpenTask(open.getFullyQualifiedName(), Set.of(shared().USER2.getId()));
    holdTermStatuses(approved, rejected);

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of());

    // With nobody left the term in review is approved, but a rejection is never turned into one.
    awaitTermStatus(open, EntityStatus.APPROVED);
    holdTermStatuses(approved, rejected);
  }

  private void awaitTermStatus(GlossaryTerm term, EntityStatus expected) {
    Awaitility.await("%s is %s".formatted(term.getName(), expected))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(() -> termStatus(term.getId()), expected::equals);
  }

  private void holdTermStatuses(GlossaryTerm approved, GlossaryTerm rejected) {
    Awaitility.await("decided terms keep their status")
        .during(HOLD)
        .atMost(HOLD_AT_MOST)
        .pollInterval(POLL)
        .until(
            () ->
                termStatus(approved.getId()) == EntityStatus.APPROVED
                    && termStatus(rejected.getId()) == EntityStatus.REJECTED);
  }

  @Test
  void termMovedToAnotherParent_movesItsSubTermsApprovalToTheNewReviewers(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER3);
    GlossaryTerm first = createTerm(glossary, null, "first", List.of(shared().USER1), List.of());
    GlossaryTerm second = createTerm(glossary, null, "second", List.of(shared().USER2), List.of());
    GlossaryTerm moved = createTerm(glossary, first, "moved", List.of(), List.of());
    GlossaryTerm child = createTerm(glossary, moved, "child", List.of(), List.of());
    HeldEdit childEdit =
        holdTermEdit(ns, child, Set.of(shared().USER1.getId(), shared().USER3.getId()));

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/glossaryTerms/" + moved.getId() + "/moveAsync",
            new MoveGlossaryTermRequest()
                .withParent(
                    new EntityReference().withId(second.getId()).withType(Entity.GLOSSARY_TERM)));

    // The child records no change of its own; it now inherits the new parent's reviewer.
    String movedChild =
        FullyQualifiedName.add(
            FullyQualifiedName.add(second.getFullyQualifiedName(), "moved"), "child");
    assertEquals(
        childEdit.task().getId(),
        awaitReviewTask(
                movedChild,
                childEdit.workflow().getId(),
                Set.of(shared().USER2.getId(), shared().USER3.getId()))
            .getId());
  }

  @Test
  void glossaryReviewerChange_neverMovesAnApprovalReassignedByHand(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm reassigned = createTerm(glossary, null, "reassigned", List.of(), List.of());
    GlossaryTerm untouched = createTerm(glossary, null, "untouched", List.of(), List.of());
    Task handled = holdTermEdit(ns, reassigned, Set.of(shared().USER1.getId())).task();
    Task followed = holdTermEdit(ns, untouched, Set.of(shared().USER1.getId())).task();
    SdkClients.adminClient()
        .tasks()
        .patch(
            handled.getId().toString(),
            MAPPER.readTree(
                "[{\"op\":\"replace\",\"path\":\"/assignees\",\"value\":[{\"id\":\"%s\",\"type\":\"user\"}]}]"
                    .formatted(shared().USER3.getId())));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER2));

    awaitAssignees(followed.getId(), Set.of(shared().USER2.getId()));
    holdAssignees(handled.getId(), Set.of(shared().USER3.getId()));
  }

  @Test
  void enforceReviewNeedingTwoApprovals_needsTwoAgainOnceASecondReviewerReturns(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER1, shared().USER2));
    GlossaryTerm term = createTerm(glossary, null, "two_again", List.of(), List.of());
    WorkflowDefinition review = deployTwoApprovalReview(ns, term.getFullyQualifiedName());
    submitDescriptionEdit(term, "held until two approve");
    Task task =
        awaitReviewTask(
            term.getFullyQualifiedName(),
            review.getId(),
            Set.of(shared().USER1.getId(), shared().USER2.getId()));
    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER1));
    awaitReviewTask(term.getFullyQualifiedName(), review.getId(), Set.of(shared().USER1.getId()));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER1, shared().USER3));
    awaitReviewTask(
        term.getFullyQualifiedName(),
        review.getId(),
        Set.of(shared().USER1.getId(), shared().USER3.getId()));
    ChangeRequestITSupport.resolveAs(
        SdkClients.user1Client(), task, "approve", TaskResolutionType.Approved, null);

    // One approval no longer closes it: the threshold lowered while one reviewer was left is back.
    awaitAssignees(task.getId(), Set.of(shared().USER3.getId()));
    assertEquals(TaskEntityStatus.Open, readTask(task.getId()).getStatus());
    ChangeRequestITSupport.resolveAs(
        SdkClients.user3Client(), task, "approve", TaskResolutionType.Approved, null);
    Awaitility.await("the held edit is published by the second approval")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                SdkClients.adminClient()
                    .glossaryTerms()
                    .get(term.getId().toString())
                    .getDescription(),
            "held until two approve"::equals);
  }

  @Test
  void enforceReviewWithARejection_isNotOpenedToOneApprovalByAnUnrelatedOwnerChange(
      TestNamespace ns) throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER1, shared().USER2));
    GlossaryTerm term = createTerm(glossary, null, "rejected_once", List.of(), List.of());
    WorkflowDefinition review = deployTwoApprovalReview(ns, term.getFullyQualifiedName());
    submitDescriptionEdit(term, "held after a rejection");
    Task task =
        awaitReviewTask(
            term.getFullyQualifiedName(),
            review.getId(),
            Set.of(shared().USER1.getId(), shared().USER2.getId()));
    ChangeRequestITSupport.resolveAs(
        SdkClients.user1Client(), task, "reject", TaskResolutionType.Rejected, null);
    awaitAssignees(task.getId(), Set.of(shared().USER2.getId()));

    // The glossary's owners change: the review's reviewers stay as they are, so nothing is moved
    // and the rejection still counts against the two approvals it needs.
    replaceOwners(SdkClients.adminClient(), Entity.GLOSSARY, glossary.getId(), shared().USER3);
    holdAssignees(task.getId(), Set.of(shared().USER2.getId()));
    ChangeRequestITSupport.resolveAs(
        SdkClients.user2Client(), task, "approve", TaskResolutionType.Approved, null);

    Awaitility.await("one approval after a rejection does not publish the edit")
        .during(HOLD)
        .atMost(HOLD_AT_MOST)
        .pollInterval(POLL)
        .until(
            () ->
                readTask(task.getId()).getStatus() == TaskEntityStatus.Open
                    && !"held after a rejection"
                        .equals(
                            SdkClients.adminClient()
                                .glossaryTerms()
                                .get(term.getId().toString())
                                .getDescription()));
  }

  @Test
  void enforceReviewNeedingTwoApprovals_isPublishedByTheOneReviewerLeft(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER1, shared().USER2));
    GlossaryTerm term = createTerm(glossary, null, "two_approvals", List.of(), List.of());
    WorkflowDefinition review = deployTwoApprovalReview(ns, term.getFullyQualifiedName());
    submitDescriptionEdit(term, "held for two approvals");
    Task task =
        awaitReviewTask(
            term.getFullyQualifiedName(),
            review.getId(),
            Set.of(shared().USER1.getId(), shared().USER2.getId()));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER3));
    awaitReviewTask(term.getFullyQualifiedName(), review.getId(), Set.of(shared().USER3.getId()));
    ChangeRequestITSupport.resolveAs(
        SdkClients.user3Client(), task, "approve", TaskResolutionType.Approved, null);

    Awaitility.await("the held edit is published by the one reviewer left")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                SdkClients.adminClient()
                    .glossaryTerms()
                    .get(term.getId().toString())
                    .getDescription(),
            "held for two approvals"::equals);
  }

  @Test
  void glossaryReviewerChange_keepsATermsOwnReviewer(TestNamespace ns) throws Exception {
    User own = shared().USER3;
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "own_reviewer", List.of(own), List.of());
    awaitOpenTask(term.getFullyQualifiedName(), Set.of(own.getId(), shared().USER1.getId()));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER2));

    awaitOpenTask(term.getFullyQualifiedName(), Set.of(own.getId(), shared().USER2.getId()));
  }

  @Test
  void termsOwnReviewerChange_isLeftToTheWorkflowRunItStartsAgain(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "own_change", List.of(), List.of());
    Task first = awaitOpenTask(term.getFullyQualifiedName(), Set.of(shared().USER1.getId()));

    patch(
        SdkClients.adminClient(),
        Entity.GLOSSARY_TERM,
        term.getId(),
        "[{\"op\":\"add\",\"path\":\"/reviewers\",\"value\":[{\"id\":\"%s\",\"type\":\"user\"}]}]"
            .formatted(shared().USER2.getId()));

    Task second =
        awaitOpenTask(
            term.getFullyQualifiedName(), Set.of(shared().USER1.getId(), shared().USER2.getId()));
    assertTrue(!second.getId().equals(first.getId()), "the workflow run must open a new task");
    Task superseded =
        Awaitility.await("superseded approval task %s is cancelled".formatted(first.getId()))
            .atMost(TIMEOUT)
            .pollInterval(POLL)
            .ignoreExceptions()
            .until(
                () -> readTask(first.getId()),
                task -> task.getStatus() == TaskEntityStatus.Cancelled);
    assertEquals(TaskEntityStatus.Cancelled, superseded.getStatus());
    assertEquals(Set.of(shared().USER1.getId()), ids(superseded.getAssignees()));
  }

  @Test
  void glossaryReviewersCleared_movesTheApprovalToTheTermsOwner(TestNamespace ns) throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "owned", List.of(), List.of(shared().USER3));
    HeldEdit edit = holdTermEdit(ns, term, Set.of(shared().USER1.getId()));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of());

    assertEquals(edit.task().getId(), awaitHeld(edit, Set.of(shared().USER3.getId())).getId());
  }

  /**
   * Deciding a term's status closes its status approval, never the review of an edit held back by
   * an Enforce workflow: that review is a separate decision about one pending change. The status
   * approval is removed first, so the held edit's review is the only open approval when the status
   * changes.
   */
  @Test
  void termStatusDecided_leavesAHeldEditsReviewOpen(TestNamespace ns) throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "decided", List.of(), List.of(shared().USER3));
    awaitTermStatus(term, EntityStatus.IN_REVIEW);
    Task statusApproval =
        awaitOpenTask(term.getFullyQualifiedName(), Set.of(shared().USER1.getId()));
    HeldEdit edit = holdTermEdit(ns, term, Set.of(shared().USER1.getId()));
    SdkClients.adminClient()
        .tasks()
        .delete(statusApproval.getId().toString(), Map.of("hardDelete", "true"));

    // A reviewer's own edit approves the term through the seeded approval workflow.
    Awaitility.await("the reviewer renames %s".formatted(term.getName()))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptionsInstanceOf(ConflictException.class)
        .until(
            () -> {
              patch(
                  SdkClients.user1Client(),
                  Entity.GLOSSARY_TERM,
                  term.getId(),
                  "[{\"op\":\"add\",\"path\":\"/displayName\",\"value\":\"Decided\"}]");
              return true;
            });
    awaitTermStatus(term, EntityStatus.APPROVED);

    Awaitility.await("the held edit's review stays open after the term is approved")
        .during(HOLD)
        .atMost(HOLD_AT_MOST)
        .pollInterval(POLL)
        .until(() -> readTask(edit.task().getId()).getStatus(), TaskEntityStatus.Open::equals);
  }

  @Test
  void glossaryReviewersCleared_approvesATermNobodyElseCanReview(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "unowned", List.of(), List.of());
    HeldEdit edit = holdTermEdit(ns, term, Set.of(shared().USER1.getId()));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of());

    // Nobody is left to review the held edit, so the step approves itself and the edit is
    // published.
    awaitDescription(term, edit.description());
    Awaitility.await("the approval task is closed")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .until(() -> readTask(edit.task().getId()).getStatus() != TaskEntityStatus.Open);
    Awaitility.await("the run records the step as approved with nobody to ask")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(() -> automaticReasons(term.getFullyQualifiedName()).contains("NoAssignees"));
  }

  @Test
  void databaseOwnerChange_movesTableReviewItsRuleAssignedThroughSchema(TestNamespace ns)
      throws Exception {
    Hierarchy hierarchy = createHierarchy(ns, shared().USER1, null);
    Task review = openTableReview(ns, hierarchy.table(), shared().USER1);

    replaceOwners(
        SdkClients.adminClient(), Entity.DATABASE, hierarchy.database().getId(), shared().USER2);

    awaitAssignees(review.getId(), Set.of(shared().USER2.getId()));
  }

  @Test
  void databaseOwnerChange_leavesTablesUnderASchemaWithItsOwnOwners(TestNamespace ns)
      throws Exception {
    Hierarchy inheriting = createHierarchy(ns, shared().USER1, null);
    DatabaseSchema ownedSchema =
        DatabaseSchemaTestFactory.create(
            inheriting.database().getFullyQualifiedName(), ns.shortPrefix("owned_schema"));
    replaceOwners(
        SdkClients.adminClient(), Entity.DATABASE_SCHEMA, ownedSchema.getId(), shared().USER3);
    Table ownedTable = TableTestFactory.createSimple(ns, ownedSchema.getFullyQualifiedName());
    Task inheritingReview = openTableReview(ns, inheriting.table(), shared().USER1);
    Task ownedReview = openTableReview(ns, ownedTable, shared().USER3);

    replaceOwners(
        SdkClients.adminClient(), Entity.DATABASE, inheriting.database().getId(), shared().USER2);

    awaitAssignees(inheritingReview.getId(), Set.of(shared().USER2.getId()));
    holdAssignees(ownedReview.getId(), Set.of(shared().USER3.getId()));
  }

  @Test
  void ownerChange_leavesTasksNoEntityWorkflowHolds(TestNamespace ns) throws Exception {
    Hierarchy hierarchy = createHierarchy(ns, shared().USER1, null);
    Task review = openTableReview(ns, hierarchy.table(), shared().USER1);
    Task described = createDescriptionTask(ns, hierarchy.table(), List.of());
    Task picked = createDescriptionTask(ns, hierarchy.table(), List.of(shared().USER3));
    Set<UUID> describedAssignees = ids(described.getAssignees());

    replaceOwners(
        SdkClients.adminClient(), Entity.DATABASE, hierarchy.database().getId(), shared().USER2);

    awaitAssignees(review.getId(), Set.of(shared().USER2.getId()));
    holdAssignees(described.getId(), describedAssignees);
    holdAssignees(picked.getId(), Set.of(shared().USER3.getId()));
  }

  @Test
  void ingestionBotOwnerChange_movesTableReviewToo(TestNamespace ns) throws Exception {
    Hierarchy hierarchy = createHierarchy(ns, shared().USER1, null);
    Task review = openTableReview(ns, hierarchy.table(), shared().USER1);

    replaceOwners(
        SdkClients.ingestionBotClient(),
        Entity.DATABASE,
        hierarchy.database().getId(),
        shared().USER2);

    awaitAssignees(review.getId(), Set.of(shared().USER2.getId()));
  }

  /** Opens an owner review of a description edit on the table, held under an Enforce workflow. */
  private Task openTableReview(TestNamespace ns, Table table, User expectedOwner) throws Exception {
    WorkflowDefinition review =
        deployReview(ns, Entity.TABLE, table.getFullyQualifiedName(), OWNERS_RULE, 1);
    patch(
        SdkClients.adminClient(),
        Entity.TABLE,
        table.getId(),
        "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"held for the owner\"}]");
    return awaitReviewTask(
        table.getFullyQualifiedName(), review.getId(), Set.of(expectedOwner.getId()));
  }

  @Test
  void glossaryDomainAdded_startsTheTermWorkflowListeningToUpdates(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "joins_domain", List.of(), List.of());
    WorkflowDefinition workflow =
        deployReview(
            ns,
            ReviewSpec.onUpdates(
                Entity.GLOSSARY_TERM,
                term.getFullyQualifiedName(),
                REVIEWERS_RULE,
                List.of(Entity.FIELD_DOMAINS)));

    addDomain(Entity.GLOSSARY, glossary.getId(), createDomain(ns, "finance"));

    awaitReviewTask(term.getFullyQualifiedName(), workflow.getId(), Set.of(shared().USER1.getId()));
  }

  @Test
  void glossaryDomainAdded_matchesACheckChangeDescriptionRuleOnTheInheritedDomain(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "checked_domain", List.of(), List.of());
    Domain domain = createDomain(ns, "checked");
    WorkflowDefinition workflow =
        deployDomainCheck(ns, term.getFullyQualifiedName(), domain.getFullyQualifiedName());

    addDomain(Entity.GLOSSARY, glossary.getId(), domain);

    // The rule reads the domain the term now inherits, so the run takes the matched branch.
    awaitReviewTask(term.getFullyQualifiedName(), workflow.getId(), Set.of(shared().USER1.getId()));
  }

  @Test
  void glossaryDomainAdded_startsNothingForAWorkflowListeningOnlyToCreates(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    String termFqn = FullyQualifiedName.add(glossary.getFullyQualifiedName(), "creates_only");
    WorkflowDefinition workflow =
        deployReview(
            ns,
            ReviewSpec.onCreatesOnly(
                Entity.GLOSSARY_TERM, termFqn, REVIEWERS_RULE, List.of(Entity.FIELD_DOMAINS)));
    createTerm(glossary, null, "creates_only", List.of(), List.of());
    // The term's creation starts the workflow, so it is deployed and listening.
    Task created = awaitReviewTask(termFqn, workflow.getId(), Set.of(shared().USER1.getId()));
    FollowingTerm control = deployFollowingTerm(ns, glossary, "creates_control");

    addDomain(Entity.GLOSSARY, glossary.getId(), createDomain(ns, "creates"));

    awaitFollowed(control);
    holdOnlyReviewTask(termFqn, workflow.getId(), created.getId());
  }

  @Test
  void glossaryDomainAdded_leavesATermWithADomainOfItsOwn(TestNamespace ns) throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "own_domain", List.of(), List.of());
    WorkflowDefinition workflow =
        deployReview(
            ns,
            ReviewSpec.onUpdates(
                Entity.GLOSSARY_TERM,
                term.getFullyQualifiedName(),
                REVIEWERS_RULE,
                List.of(Entity.FIELD_DOMAINS)));
    // The term's own domain is its own change: the workflow starts on it.
    addDomain(Entity.GLOSSARY_TERM, term.getId(), createDomain(ns, "own"));
    Task own =
        awaitReviewTask(
            term.getFullyQualifiedName(), workflow.getId(), Set.of(shared().USER1.getId()));
    FollowingTerm control = deployFollowingTerm(ns, glossary, "own_control");

    addDomain(Entity.GLOSSARY, glossary.getId(), createDomain(ns, "parent"));

    awaitFollowed(control);
    // The glossary's domain does not reach a term with one of its own, so nothing replaces it.
    holdOnlyReviewTask(term.getFullyQualifiedName(), workflow.getId(), own.getId());
  }

  @Test
  void databaseOwnerChange_startsTableWorkflowsUnlessASchemaOwnsItsTables(TestNamespace ns)
      throws Exception {
    Hierarchy inheriting = createHierarchy(ns, shared().USER1, null);
    DatabaseSchema ownedSchema =
        DatabaseSchemaTestFactory.create(
            inheriting.database().getFullyQualifiedName(), ns.shortPrefix("owning_schema"));
    Table ownedTable = TableTestFactory.createSimple(ns, ownedSchema.getFullyQualifiedName());
    WorkflowDefinition inheritingReview = deployOwnersOnInheritedChanges(ns, inheriting.table());
    WorkflowDefinition ownedReview = deployOwnersOnInheritedChanges(ns, ownedTable);
    // The schema's own owner is inherited by its table: that starts the table's workflow.
    replaceOwners(
        SdkClients.adminClient(), Entity.DATABASE_SCHEMA, ownedSchema.getId(), shared().USER3);
    Task schemaOwners =
        awaitReviewTask(
            ownedTable.getFullyQualifiedName(),
            ownedReview.getId(),
            Set.of(shared().USER3.getId()));

    replaceOwners(
        SdkClients.adminClient(), Entity.DATABASE, inheriting.database().getId(), shared().USER2);

    awaitReviewTask(
        inheriting.table().getFullyQualifiedName(),
        inheritingReview.getId(),
        Set.of(shared().USER2.getId()));
    holdOnlyReviewTask(
        ownedTable.getFullyQualifiedName(), ownedReview.getId(), schemaOwners.getId());
  }

  @Test
  void databaseOwnerChange_replacesAnOpenTableReviewWithoutAlsoMovingIt(TestNamespace ns)
      throws Exception {
    Hierarchy hierarchy = createHierarchy(ns, shared().USER1, null);
    WorkflowDefinition review =
        deployReview(
            ns,
            ReviewSpec.onUpdates(
                Entity.TABLE,
                hierarchy.table().getFullyQualifiedName(),
                OWNERS_RULE,
                List.of("description", Entity.FIELD_OWNERS)));
    patch(
        SdkClients.adminClient(),
        Entity.TABLE,
        hierarchy.table().getId(),
        "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"reviewed edit\"}]");
    Task first =
        awaitReviewTask(
            hierarchy.table().getFullyQualifiedName(),
            review.getId(),
            Set.of(shared().USER1.getId()));

    replaceOwners(
        SdkClients.adminClient(), Entity.DATABASE, hierarchy.database().getId(), shared().USER2);

    Task replacing =
        awaitReviewTask(
            hierarchy.table().getFullyQualifiedName(),
            review.getId(),
            Set.of(shared().USER2.getId()));
    assertNotEquals(first.getId(), replacing.getId());
    Awaitility.await("the replaced review is closed with the assignees it had")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .until(() -> readTask(first.getId()).getStatus() != TaskEntityStatus.Open);
    assertEquals(Set.of(shared().USER1.getId()), ids(readTask(first.getId()).getAssignees()));
  }

  @Test
  void inheritedFieldsDeclaredAreTheOnesRepositoriesInherit(TestNamespace ns) throws Exception {
    Hierarchy hierarchy = createHierarchy(ns, shared().USER1, null);
    Domain domain = createDomain(ns, "declared");
    addDomain(Entity.DATABASE, hierarchy.database().getId(), domain);
    Glossary glossary = createGlossary(ns, shared().USER2);
    replaceOwners(SdkClients.adminClient(), Entity.GLOSSARY, glossary.getId(), shared().USER3);
    addDomain(Entity.GLOSSARY, glossary.getId(), domain);
    GlossaryTerm term = createTerm(glossary, null, "declared", List.of(), List.of());

    Table table =
        SdkClients.adminClient()
            .tables()
            .get(hierarchy.table().getId().toString(), "owners,domains");
    GlossaryTerm readTerm =
        SdkClients.adminClient()
            .glossaryTerms()
            .get(term.getId().toString(), "owners,domains,reviewers");

    assertInheritedThrough(
        Entity.TABLE, List.of(Entity.DATABASE_SCHEMA), table.getOwners(), Entity.FIELD_OWNERS);
    assertInheritedThrough(
        Entity.TABLE, List.of(Entity.DATABASE_SCHEMA), table.getDomains(), Entity.FIELD_DOMAINS);
    assertInheritedThrough(
        Entity.GLOSSARY_TERM, List.of(Entity.GLOSSARY), readTerm.getOwners(), Entity.FIELD_OWNERS);
    assertInheritedThrough(
        Entity.GLOSSARY_TERM,
        List.of(Entity.GLOSSARY),
        readTerm.getDomains(),
        Entity.FIELD_DOMAINS);
    assertInheritedThrough(
        Entity.GLOSSARY_TERM,
        List.of(Entity.GLOSSARY),
        readTerm.getReviewers(),
        Entity.FIELD_REVIEWERS);
  }

  // The read shows the field inherited, and the declaration lists it for the parent it comes from.
  private static void assertInheritedThrough(
      String childType, List<String> parentTypes, List<EntityReference> read, String field) {
    assertFalse(read == null || read.isEmpty(), "%s inherits %s".formatted(childType, field));
    assertTrue(read.stream().allMatch(reference -> Boolean.TRUE.equals(reference.getInherited())));
    assertTrue(
        parentTypes.stream()
            .anyMatch(
                parentType ->
                    InheritedFields.inheritedFrom(childType, parentType).contains(field)));
  }

  private WorkflowDefinition deployOwnersOnInheritedChanges(TestNamespace ns, Table table)
      throws Exception {
    return deployReview(
        ns,
        ReviewSpec.onUpdates(
            Entity.TABLE,
            table.getFullyQualifiedName(),
            OWNERS_RULE,
            List.of(Entity.FIELD_OWNERS)));
  }

  private Domain createDomain(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix("domain_" + name))
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("Domain children inherit"));
  }

  private void addDomain(String entityType, UUID id, Domain domain) throws Exception {
    patch(
        SdkClients.adminClient(),
        entityType,
        id,
        "[{\"op\":\"add\",\"path\":\"/domains\",\"value\":[{\"id\":\"%s\",\"type\":\"domain\"}]}]"
            .formatted(domain.getId()));
  }

  // Start -> a domains rule -> (matched) a reviewers approval, (not matched) the end; it starts on
  // inherited domain changes.
  private WorkflowDefinition deployDomainCheck(TestNamespace ns, String termFqn, String domainFqn)
      throws Exception {
    String name =
        "Wf" + ns.shortPrefix("domaincheck" + UUID.randomUUID().toString().substring(0, 6));
    String json =
        """
        {
          "name": "%s",
          "displayName": "Domain check",
          "description": "Reviews a term that inherits the checked domain.",
          "config": {"storeStageStatus": true},
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "approvalMode": "Default",
              "entityTypes": ["glossaryTerm"],
              "events": ["Updated"],
              "exclude": [],
              "include": ["domains"],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "Start"},
            {"type": "automatedTask", "subType": "checkChangeDescriptionTask", "name": "CheckDomain",
             "config": {"condition": "OR", "rules": {"domains": ["%s"]}},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"type": "userTask", "subType": "userApprovalTask", "name": "Approve",
             "config": {"assignees": %s, "approvalThreshold": 1, "rejectionThreshold": 1},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"type": "endEvent", "subType": "endEvent", "name": "NotCheckedEnd"},
            {"type": "endEvent", "subType": "endEvent", "name": "ApprovedEnd"},
            {"type": "endEvent", "subType": "endEvent", "name": "RejectedEnd"}
          ],
          "edges": [
            {"from": "Start", "to": "CheckDomain"},
            {"from": "CheckDomain", "to": "NotCheckedEnd", "condition": "false"},
            {"from": "CheckDomain", "to": "Approve", "condition": "true"},
            {"from": "Approve", "to": "ApprovedEnd", "condition": "approve"},
            {"from": "Approve", "to": "RejectedEnd", "condition": "reject"}
          ]
        }
        """
            .formatted(
                name,
                ChangeRequestITSupport.filterScopedTo(Entity.GLOSSARY_TERM, termFqn),
                domainFqn,
                REVIEWERS_RULE);
    WorkflowDefinition workflow =
        ns.trackRoot(
            Entity.WORKFLOW_DEFINITION,
            SdkClients.adminClient()
                .workflowDefinitions()
                .create(JsonUtils.readValue(json, CreateWorkflowDefinition.class)));
    Awaitility.await("workflow %s deployed".formatted(name))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                Boolean.TRUE.equals(
                    SdkClients.adminClient()
                        .workflowDefinitions()
                        .get(workflow.getId().toString(), "deployed")
                        .getDeployed()));
    return workflow;
  }

  /** A term that follows its glossary under a workflow that starts on inherited changes. */
  private record FollowingTerm(GlossaryTerm term, WorkflowDefinition workflow, User reviewer) {}

  // A negative check holds only after this control saw the same parent change reach its term, so
  // it cannot pass merely because the fan-out had not run yet.
  private FollowingTerm deployFollowingTerm(TestNamespace ns, Glossary glossary, String name)
      throws Exception {
    GlossaryTerm term = createTerm(glossary, null, name, List.of(), List.of());
    WorkflowDefinition workflow =
        deployReview(
            ns,
            ReviewSpec.onUpdates(
                Entity.GLOSSARY_TERM,
                term.getFullyQualifiedName(),
                REVIEWERS_RULE,
                List.of(Entity.FIELD_DOMAINS)));
    return new FollowingTerm(term, workflow, shared().USER1);
  }

  private void awaitFollowed(FollowingTerm control) {
    awaitReviewTask(
        control.term().getFullyQualifiedName(),
        control.workflow().getId(),
        Set.of(control.reviewer().getId()));
  }

  // The workflow's only open review on the entity stays the given one: no run replaced it.
  private void holdOnlyReviewTask(String aboutFqn, UUID workflowId, UUID expectedTaskId) {
    Map<String, String> filters =
        Map.of(
            "limit",
            "100",
            "status",
            TaskEntityStatus.Open.value(),
            "aboutEntity",
            aboutFqn,
            "fields",
            "about");
    Awaitility.await("only review %s on %s".formatted(expectedTaskId, aboutFqn))
        .during(HOLD)
        .atMost(HOLD_AT_MOST)
        .pollInterval(POLL)
        .until(
            () ->
                SdkClients.adminClient().tasks().listWithFilters(filters).getData().stream()
                    .filter(task -> workflowId.equals(task.getWorkflowDefinitionId()))
                    .map(Task::getId)
                    .toList()
                    .equals(List.of(expectedTaskId)));
  }

  private void holdNoReviewTask(String aboutFqn, UUID workflowId) {
    Map<String, String> filters =
        Map.of(
            "limit",
            "100",
            "status",
            TaskEntityStatus.Open.value(),
            "aboutEntity",
            aboutFqn,
            "fields",
            "about");
    Awaitility.await("no review on %s".formatted(aboutFqn))
        .during(HOLD)
        .atMost(HOLD_AT_MOST)
        .pollInterval(POLL)
        .until(
            () ->
                SdkClients.adminClient().tasks().listWithFilters(filters).getData().stream()
                    .noneMatch(task -> workflowId.equals(task.getWorkflowDefinitionId())));
  }

  private record Hierarchy(
      DatabaseService service, Database database, DatabaseSchema schema, Table table) {}

  private Hierarchy createHierarchy(TestNamespace ns, User databaseOwner, User schemaOwner)
      throws Exception {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Database database = DatabaseTestFactory.create(ns, service.getFullyQualifiedName());
    replaceOwners(SdkClients.adminClient(), Entity.DATABASE, database.getId(), databaseOwner);
    DatabaseSchema schema = DatabaseSchemaTestFactory.create(ns, database.getFullyQualifiedName());
    if (schemaOwner != null) {
      replaceOwners(SdkClients.adminClient(), Entity.DATABASE_SCHEMA, schema.getId(), schemaOwner);
    }
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    return new Hierarchy(service, database, schema, table);
  }

  private Glossary createGlossary(TestNamespace ns, User reviewer) {
    return ns.trackRoot(
        Entity.GLOSSARY,
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("derived"))
                    .withDescription("Glossary whose reviewers its terms inherit")
                    .withReviewers(List.of(reviewer.getEntityReference()))));
  }

  private GlossaryTerm createTerm(
      Glossary glossary,
      GlossaryTerm parent,
      String name,
      List<User> reviewers,
      List<User> owners) {
    CreateGlossaryTerm create =
        new CreateGlossaryTerm()
            .withName(name)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("A term that needs approval")
            .withReviewers(reviewers.stream().map(User::getEntityReference).toList())
            .withOwners(owners.stream().map(User::getEntityReference).toList());
    if (parent != null) {
      create.withParent(parent.getFullyQualifiedName());
    }
    return SdkClients.adminClient().glossaryTerms().create(create);
  }

  private Task createDescriptionTask(TestNamespace ns, Table table, List<User> assignees) {
    CreateTask create =
        new CreateTask()
            .withName(ns.prefix("describe"))
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(TaskResourceIT.entityLink(Entity.TABLE, table.getFullyQualifiedName()))
            .withAssignees(assignees.stream().map(User::getFullyQualifiedName).toList())
            .withPayload(
                new DescriptionUpdatePayload()
                    .withFieldPath("description")
                    .withCurrentDescription(table.getDescription())
                    .withNewDescription("A better description"));
    Task task = SdkClients.adminClient().tasks().create(create);
    TaskResourceIT.awaitTaskReadyForWorkflowResolution(task.getId());
    return readTask(task.getId());
  }

  private void replaceReviewers(String entityType, UUID id, List<User> reviewers) throws Exception {
    String value =
        reviewers.stream()
            .map(user -> "{\"id\":\"%s\",\"type\":\"user\"}".formatted(user.getId()))
            .collect(Collectors.joining(",", "[", "]"));
    patch(
        SdkClients.adminClient(),
        entityType,
        id,
        "[{\"op\":\"add\",\"path\":\"/reviewers\",\"value\":%s}]".formatted(value));
  }

  private void replaceOwners(OpenMetadataClient client, String entityType, UUID id, User owner)
      throws Exception {
    patch(
        client,
        entityType,
        id,
        "[{\"op\":\"add\",\"path\":\"/owners\",\"value\":[{\"id\":\"%s\",\"type\":\"user\"}]}]"
            .formatted(owner.getId()));
  }

  private void patch(OpenMetadataClient client, String entityType, UUID id, String patch)
      throws Exception {
    var json = MAPPER.readTree(patch);
    switch (entityType) {
      case Entity.GLOSSARY -> client.glossaries().patch(id.toString(), json);
      case Entity.DATABASE -> client.databases().patch(id.toString(), json);
      case Entity.DATABASE_SCHEMA -> client.databaseSchemas().patch(id.toString(), json);
      case Entity.GLOSSARY_TERM -> client.glossaryTerms().patch(id.toString(), json);
      case Entity.TABLE -> client.tables().patch(id.toString(), json);
      default -> throw new IllegalArgumentException("Unsupported type %s".formatted(entityType));
    }
  }

  /** An Enforce review of the one term that needs two approvals from its reviewers. */
  private WorkflowDefinition deployTwoApprovalReview(TestNamespace ns, String termFqn)
      throws Exception {
    return deployReview(ns, Entity.GLOSSARY_TERM, termFqn, REVIEWERS_RULE, 2);
  }

  /** The review a test deploys, scoped to one entity by FQN. */
  private record ReviewSpec(
      String entityType,
      String fqn,
      String assigneeRule,
      int threshold,
      String approvalMode,
      List<String> include,
      List<String> events) {

    static ReviewSpec heldDescription(
        String entityType, String fqn, String assigneeRule, int threshold) {
      return new ReviewSpec(
          entityType,
          fqn,
          assigneeRule,
          threshold,
          "Enforce",
          List.of("description"),
          List.of("Updated"));
    }

    static ReviewSpec onUpdates(
        String entityType, String fqn, String assigneeRule, List<String> include) {
      return new ReviewSpec(
          entityType, fqn, assigneeRule, 1, "Default", include, List.of("Updated"));
    }

    static ReviewSpec onCreatesOnly(
        String entityType, String fqn, String assigneeRule, List<String> include) {
      return new ReviewSpec(
          entityType, fqn, assigneeRule, 1, "Default", include, List.of("Created"));
    }
  }

  private WorkflowDefinition deployReview(
      TestNamespace ns, String entityType, String fqn, String assigneeRule, int threshold)
      throws Exception {
    return deployReview(ns, ReviewSpec.heldDescription(entityType, fqn, assigneeRule, threshold));
  }

  /** A description edit held by an Enforce review of one term, and the review's open task. */
  private record HeldEdit(WorkflowDefinition workflow, Task task, String fqn, String description) {}

  private Task awaitHeld(HeldEdit edit, Set<UUID> expected) {
    return awaitReviewTask(edit.fqn(), edit.workflow().getId(), expected);
  }

  private HeldEdit holdTermEdit(TestNamespace ns, GlossaryTerm term, Set<UUID> expected)
      throws Exception {
    String fqn = term.getFullyQualifiedName();
    WorkflowDefinition review = deployReview(ns, Entity.GLOSSARY_TERM, fqn, REVIEWERS_RULE, 1);
    String description = "held edit of " + term.getName();
    submitDescriptionEdit(term, description);
    return new HeldEdit(review, awaitReviewTask(fqn, review.getId(), expected), fqn, description);
  }

  // The seeded approval may still be writing the new term's status; its 409 asks to retry.
  private void submitDescriptionEdit(GlossaryTerm term, String description) {
    Awaitility.await("the description edit of %s is submitted".formatted(term.getName()))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptionsInstanceOf(ConflictException.class)
        .until(
            () -> {
              patch(
                  SdkClients.adminClient(),
                  Entity.GLOSSARY_TERM,
                  term.getId(),
                  "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"%s\"}]"
                      .formatted(description));
              return true;
            });
  }

  private void awaitDescription(GlossaryTerm term, String description) {
    Awaitility.await("the held edit of %s is published".formatted(term.getName()))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                SdkClients.adminClient()
                    .glossaryTerms()
                    .get(term.getId().toString())
                    .getDescription(),
            description::equals);
  }

  private WorkflowDefinition deployReview(TestNamespace ns, ReviewSpec spec) throws Exception {
    String name = "Wf" + ns.shortPrefix("review" + UUID.randomUUID().toString().substring(0, 8));
    String json =
        """
        {
          "name": "%s",
          "displayName": "Description review",
          "description": "Holds description edits until the review approves them.",
          "config": {"storeStageStatus": true},
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "approvalMode": "%s",
              "entityTypes": ["%s"],
              "events": %s,
              "exclude": [],
              "include": %s,
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "Start"},
            {"type": "userTask", "subType": "userApprovalTask", "name": "Approve",
             "config": {"assignees": %s,
                        "approvalThreshold": %d, "rejectionThreshold": %d, "stageId": "review",
                        "stageDisplayName": "Review", "taskStatus": "Open",
                        "assigneeStrategy": "reviewers-and-assignees",
                        "transitionMetadata": [
                          {"id": "approve", "label": "Approve", "targetStageId": "approved",
                           "targetTaskStatus": "Approved", "resolutionType": "Approved",
                           "formRef": "approve", "requiresComment": false},
                          {"id": "reject", "label": "Reject", "targetStageId": "rejected",
                           "targetTaskStatus": "Rejected", "resolutionType": "Rejected",
                           "formRef": "reject", "requiresComment": true}]},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"type": "endEvent", "subType": "endEvent", "name": "ApprovedEnd"},
            {"type": "endEvent", "subType": "endEvent", "name": "RejectedEnd"}
          ],
          "edges": [
            {"from": "Start", "to": "Approve"},
            {"from": "Approve", "to": "ApprovedEnd", "condition": "approve"},
            {"from": "Approve", "to": "RejectedEnd", "condition": "reject"}
          ]
        }
        """
            .formatted(
                name,
                spec.approvalMode(),
                spec.entityType(),
                JsonUtils.pojoToJson(spec.events()),
                JsonUtils.pojoToJson(spec.include()),
                ChangeRequestITSupport.filterScopedTo(spec.entityType(), spec.fqn()),
                spec.assigneeRule(),
                spec.threshold(),
                spec.threshold());
    WorkflowDefinition workflow =
        ns.trackRoot(
            Entity.WORKFLOW_DEFINITION,
            SdkClients.adminClient()
                .workflowDefinitions()
                .create(JsonUtils.readValue(json, CreateWorkflowDefinition.class)));
    Awaitility.await("workflow %s deployed".formatted(name))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                Boolean.TRUE.equals(
                    SdkClients.adminClient()
                        .workflowDefinitions()
                        .get(workflow.getId().toString(), "deployed")
                        .getDeployed()));
    return workflow;
  }

  /** The open task the given workflow holds about exactly this entity, once it has these users. */
  private Task awaitReviewTask(String aboutFqn, UUID workflowId, Set<UUID> expectedAssignees) {
    Map<String, String> filters =
        Map.of(
            "limit",
            "100",
            "status",
            TaskEntityStatus.Open.value(),
            "aboutEntity",
            aboutFqn,
            "fields",
            "assignees,about");
    return Awaitility.await("review on %s assigned to %s".formatted(aboutFqn, expectedAssignees))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                SdkClients.adminClient().tasks().listWithFilters(filters).getData().stream()
                    .filter(task -> aboutFqn.equals(task.getAbout().getFullyQualifiedName()))
                    .filter(task -> workflowId.equals(task.getWorkflowDefinitionId()))
                    .findFirst()
                    .map(task -> readTask(task.getId()))
                    .orElse(null),
            task -> task != null && expectedAssignees.equals(ids(task.getAssignees())));
  }

  /** The one open task about exactly this entity, once its assignees are the expected users. */
  private Task awaitOpenTask(String aboutFqn, Set<UUID> expectedAssignees) {
    Map<String, String> filters =
        Map.of(
            "limit",
            "100",
            "status",
            TaskEntityStatus.Open.value(),
            "aboutEntity",
            aboutFqn,
            "fields",
            "assignees,about");
    return Awaitility.await("open task on %s assigned to %s".formatted(aboutFqn, expectedAssignees))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () -> openTaskAbout(filters, aboutFqn),
            task -> task != null && expectedAssignees.equals(ids(task.getAssignees())));
  }

  // The edit starts the term's approval again while a reviewer resolves the open one: the newer
  // run opens its task at once and supersedes the approval only once the resolution ends.
  private void editSupersedesTheApprovalOnlyOnceItsResolutionEnds(
      TestNamespace ns, String termName, Function<Task, AutoCloseable> resolutionInProgress)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, termName, List.of(), List.of());
    Task approval = awaitOpenTask(term.getFullyQualifiedName(), Set.of(shared().USER1.getId()));

    Task restarted;
    try (AutoCloseable ignored = resolutionInProgress.apply(approval)) {
      patch(
          SdkClients.adminClient(),
          Entity.GLOSSARY_TERM,
          term.getId(),
          "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"edited while resolving\"}]");
      restarted = awaitNewerOpenTask(term.getFullyQualifiedName(), approval.getId());
      Awaitility.await("the approval being resolved stays open")
          .during(Duration.ofSeconds(5))
          .atMost(Duration.ofSeconds(10))
          .pollInterval(Duration.ofSeconds(1))
          .until(() -> readTask(approval.getId()).getStatus() == TaskEntityStatus.Open);
    }

    Awaitility.await("the newer run supersedes the approval once its resolution ends")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .until(() -> readTask(approval.getId()).getStatus() == TaskEntityStatus.Cancelled);
    assertEquals(TaskEntityStatus.Open, readTask(restarted.getId()).getStatus());
  }

  // Another server resolving or superseding a task holds the task's lock on a database connection
  // of its own. The database is all the servers share, so the lock taken here on a second
  // connection is all this server can see of that other one.
  /** Calls terminate directly, since the SDK client does not expose a 2xx status code. */
  private static HttpResponse<String> terminate(String workflowInstanceId)
      throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(
                URI.create(
                    "%s/v1/governance/workflowInstances/%s/terminate"
                        .formatted(SdkClients.baseUrl(), workflowInstanceId)))
            .header("Authorization", "Bearer %s".formatted(SdkClients.getAdminToken()))
            .POST(HttpRequest.BodyPublishers.noBody())
            .build();
    try (HttpClient http = HttpClient.newHttpClient()) {
      return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
  }

  // These tests hold a task the way the server's own resolution does, so they need its JVM.
  private static void requireEmbeddedServer() {
    assumeFalse(OssTestServer.isExternalMode(), "Holds a task inside the embedded server's JVM");
  }

  private static AutoCloseable anotherServerHolds(Task task) {
    TaskLocks.Held held =
        new DatabaseTaskLocks(
                Entity.getJdbi(), Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL()))
            .acquire(task.getId(), Duration.ZERO)
            .orElseThrow();
    return held::release;
  }

  private Task awaitNewerOpenTask(String aboutFqn, UUID olderTaskId) {
    Map<String, String> filters =
        Map.of(
            "limit",
            "100",
            "status",
            TaskEntityStatus.Open.value(),
            "aboutEntity",
            aboutFqn,
            "fields",
            "about");
    return Awaitility.await("an open task on %s newer than %s".formatted(aboutFqn, olderTaskId))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                SdkClients.adminClient().tasks().listWithFilters(filters).getData().stream()
                    .filter(task -> aboutFqn.equals(task.getAbout().getFullyQualifiedName()))
                    .filter(task -> !olderTaskId.equals(task.getId()))
                    .findFirst()
                    .orElse(null),
            task -> task != null);
  }

  private Task openTaskAbout(Map<String, String> filters, String aboutFqn) {
    return SdkClients.adminClient().tasks().listWithFilters(filters).getData().stream()
        .filter(task -> aboutFqn.equals(task.getAbout().getFullyQualifiedName()))
        .findFirst()
        .map(task -> readTask(task.getId()))
        .orElse(null);
  }

  private void awaitAssignees(UUID taskId, Set<UUID> expected) {
    Awaitility.await("task %s assigned to %s".formatted(taskId, expected))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(() -> ids(readTask(taskId).getAssignees()), expected::equals);
  }

  /** The task keeps these assignees for as long as a refresh could still be walking to it. */
  private void holdAssignees(UUID taskId, Set<UUID> expected) {
    Awaitility.await("task %s keeps %s".formatted(taskId, expected))
        .during(HOLD)
        .atMost(HOLD_AT_MOST)
        .pollInterval(POLL)
        .until(() -> ids(readTask(taskId).getAssignees()), expected::equals);
  }

  private Task readTask(UUID taskId) {
    return SdkClients.adminClient().tasks().get(taskId.toString(), "assignees,about");
  }

  private EntityStatus termStatus(UUID termId) {
    return SdkClients.adminClient().glossaryTerms().get(termId.toString()).getEntityStatus();
  }

  /** The automatic reasons recorded on the approval outcomes of the term's workflow runs. */
  private static Set<String> automaticReasons(String termFqn) throws Exception {
    long now = System.currentTimeMillis();
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("entityLink", "<#E::%s::%s>".formatted(Entity.GLOSSARY_TERM, termFqn))
            .queryParam("startTs", String.valueOf(now - Duration.ofHours(1).toMillis()))
            .queryParam("endTs", String.valueOf(now + Duration.ofHours(1).toMillis()))
            .queryParam("limit", "50")
            .build();
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/governance/workflowInstances", null, options);
    Set<String> reasons = new HashSet<>();
    for (JsonNode run : MAPPER.readTree(response).path("data")) {
      for (JsonNode approval : run.path("variables").path("approvals")) {
        if (approval.hasNonNull("automaticReason")) {
          reasons.add(approval.get("automaticReason").asText());
        }
      }
    }
    return reasons;
  }

  private static Set<UUID> ids(List<EntityReference> references) {
    return references == null
        ? Set.of()
        : references.stream().map(EntityReference::getId).collect(Collectors.toSet());
  }
}
