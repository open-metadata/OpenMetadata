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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.ChangeRequestITSupport.*;
import static org.openmetadata.service.util.RestUtil.PENDING_CHANGE_HEADER;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.changeRequest.ApprovalDecision;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.DecisionType;
import org.openmetadata.schema.governance.workflows.ApprovalOutcome;
import org.openmetadata.schema.governance.workflows.ApprovalOutcomeDecision;
import org.openmetadata.schema.governance.workflows.AutomaticApprovalReason;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.service.governance.approval.ApprovalDecisionService;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(
    value = SharedResourceLocks.GOVERNANCE_HOOK_WORKFLOWS,
    mode = ResourceAccessMode.READ_WRITE)
@ExtendWith(TestNamespaceExtension.class)
class ChangeRequestDecisionIT extends BaseWorkflowDefinitionIT {
  private static final String INCLUDE_DESCRIPTION = "\"description\"";

  private Glossary gated(TestNamespace ns) {
    Glossary glossary =
        gatedGlossaryOwnedBy(ns, "dn", SharedEntities.get().USER2.getEntityReference());
    deployHookWorkflow(
        ns, INCLUDE_DESCRIPTION, "", filterScopedTo(glossary.getFullyQualifiedName()));
    return glossary;
  }

  private void stageAsUser2(Glossary glossary, String value) {
    patchAs(
        SdkClients.user2Client(),
        glossary.getId(),
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"%s\"}]".formatted(value));
  }

  @Test
  void taskIsLinkedToTheRequest(TestNamespace ns) {
    Glossary glossary = gated(ns);
    stageAsUser2(glossary, "v1");
    Task task = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    assertEquals(task.getId(), onlyPendingRequest(glossary.getId()).getTaskId());
    assertTrue(taskPayloadJson(task.getId()).contains("\"changeRequestRevision\":1"));
  }

  @Test
  void reviewerDecisionIsRecordedForTheActiveRevision(TestNamespace ns) {
    Glossary glossary = gated(ns);
    stageAsUser2(glossary, "v1");
    Task task = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    ChangeRequest request = onlyPendingRequest(glossary.getId());
    resolveAs(SdkClients.user1Client(), task, "reject", TaskResolutionType.Rejected, 1);
    List<ApprovalDecision> decisions =
        ApprovalDecisionService.decisions(request.getActiveRevisionId());
    assertEquals(1, decisions.size());
    assertEquals(DecisionType.REJECT, decisions.get(0).getDecision());
    assertEquals(SharedEntities.get().USER1.getName(), decisions.get(0).getDecidedBy());
  }

  @Test
  void anAdminWhoIsNotAssignedCannotApproveTheirOwnChangeRequest(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns);
    deployHookWorkflow(
        ns, INCLUDE_DESCRIPTION, "", filterScopedTo(glossary.getFullyQualifiedName()));
    patchDescription(glossary.getId(), "admin's own change");
    Task task = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    ForbiddenException error =
        assertThrows(
            ForbiddenException.class,
            () ->
                resolveAs(
                    SdkClients.adminClient(), task, "approve", TaskResolutionType.Approved, 1));
    assertTrue(error.getMessage().contains("is not an assignee of this approval"));
    assertEquals(PUBLISHED, descriptionOf(glossary.getId()));
  }

  @Test
  void impersonatedApprovalIsRefused(TestNamespace ns) {
    Glossary glossary = gated(ns);
    stageAsUser2(glossary, "v1");
    Task task = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    User botUser = createBotUser(ns, "rev");
    createBot(ns.prefix("rev_bot"), botUser, true);
    var asReviewer =
        impersonationClient(generateBotToken(botUser), SharedEntities.get().USER1.getName());
    assertThrows(
        ForbiddenException.class,
        () -> resolveAs(asReviewer, task, "approve", TaskResolutionType.Approved, 1));
    assertEquals(PUBLISHED, descriptionOf(glossary.getId()));
  }

  @Test
  void decisionOnSupersededRevisionIsRejected(TestNamespace ns) {
    Glossary glossary = gated(ns);
    stageAsUser2(glossary, "v1");
    Task first = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    stageAsUser2(glossary, "v2");
    Task second = awaitNewOpenApprovalTask(glossary.getFullyQualifiedName(), first.getId());
    ConflictException error =
        assertThrows(
            ConflictException.class,
            () ->
                resolveAs(
                    SdkClients.user1Client(), second, "approve", TaskResolutionType.Approved, 1));
    assertTrue(error.getMessage().contains("active revision is 2"));
    assertEquals(PUBLISHED, descriptionOf(glossary.getId()));
    assertNotEquals(
        TaskEntityStatus.Open,
        SdkClients.adminClient().tasks().get(first.getId().toString()).getStatus());
  }

  @Test
  void omittedRevisionIsTakenFromTheReviewTask(TestNamespace ns) {
    Glossary glossary = gated(ns);
    stageAsUser2(glossary, "v1");
    Task task = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    ChangeRequest request = onlyPendingRequest(glossary.getId());
    resolveAs(SdkClients.user1Client(), task, "reject", TaskResolutionType.Rejected, null);
    List<ApprovalDecision> decisions =
        ApprovalDecisionService.decisions(request.getActiveRevisionId());
    assertEquals(1, decisions.get(0).getRevisionNumber());
  }

  @Test
  void test_aChangeReviewersCannotAgreeOnIsNotPublishedAndTheRestGoesOn(TestNamespace ns)
      throws Exception {
    Glossary glossary =
        partialDecisionGlossary(ns, "partialDispute", 2, List.of("description", "displayName"));
    String requestId = submit(glossary, descriptionAndDisplayName("disputed text", "agreed name"));
    Task task = awaitRequestTask(requestId, glossary);

    resolveChanges(
        SdkClients.user1Client(), task, TaskResolutionType.Approved, approve("description"));
    resolveChanges(
        SdkClients.user3Client(), task, TaskResolutionType.Rejected, reject("description"));

    await("description of " + requestId + " out of reach of agreement")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals("NotAgreed", outcomeOf(requestId, "description")));
    assertEquals("Pending", changeRequest(requestId).get("status").asText());
    assertEquals("Pending", outcomeOf(requestId, "displayName"));
    assertEquals(PUBLISHED_DESCRIPTION, currentDescriptionOf(glossary));
    assertEquals(task.getId(), awaitRequestTask(requestId, glossary).getId());
    await("comment on " + task.getId() + " explaining the disagreement")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertTrue(
                    SdkClients.adminClient()
                        .tasks()
                        .get(task.getId().toString(), "*")
                        .getComments()
                        .stream()
                        .anyMatch(
                            comment ->
                                comment
                                    .getMessage()
                                    .contains("Reviewers could not agree on description"))));

    resolveChanges(
        SdkClients.user1Client(), task, TaskResolutionType.Approved, approve("displayName"));
    resolveChanges(
        SdkClients.user3Client(), task, TaskResolutionType.Approved, approve("displayName"));

    awaitRequestStatus(requestId, "Applied");
    Glossary after = glossaryById(glossary);
    assertEquals("agreed name", after.getDisplayName());
    assertEquals(PUBLISHED_DESCRIPTION, after.getDescription());
    awaitTaskClosed(glossary, task);
  }

  @Test
  void test_adminOverridePublishesWithoutReview(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "override");
    String requestId = submitDescription(glossary, "published by override");
    Task task = awaitRequestTask(requestId, glossary);

    OpenMetadataException notAdmin =
        assertThrows(
            OpenMetadataException.class,
            () -> override(SdkClients.user1Client(), requestId, 1, "reviewer is not an admin"));
    assertEquals(403, notAdmin.getStatusCode());
    OpenMetadataException staleRevision =
        assertThrows(
            OpenMetadataException.class,
            () -> override(SdkClients.adminClient(), requestId, 2, "wrong revision"));
    assertEquals(409, staleRevision.getStatusCode());
    assertEquals(PUBLISHED_DESCRIPTION, currentDescriptionOf(glossary));

    override(SdkClients.adminClient(), requestId, 1, "urgent fix");

    assertEquals("Applied", changeRequest(requestId).get("status").asText());
    assertEquals("published by override", currentDescriptionOf(glossary));
    awaitTaskClosed(glossary, task);
    JsonNode decisions = requestHistory(requestId, "decisions");
    assertEquals("Override", decisions.get(0).get("decision").asText());
    assertEquals("admin", decisions.get(0).get("decidedBy").asText());
    assertEquals("urgent fix", decisions.get(0).get("comment").asText());
    assertEquals(
        List.of("Submitted", "Overridden", "Approved", "Applied"),
        eventTypes(requestHistory(requestId, "events")));
  }

  // Parent and glossary place a term together; approving the parent alone would file it under
  // the target glossary while it still belongs to its own.
  @Test
  void test_approvingOnlyTheParentOfACrossGlossaryMoveIsRefused(TestNamespace ns) throws Exception {
    MoveFixture fixture = moveFixture(ns, "moveSplit");
    Glossary target = createReviewedGlossary(ns, "moveSplitTarget");
    GlossaryTerm targetParent = createTerm(target, null, "Pipeline");
    awaitGlossaryTermStatus(SdkClients.adminClient(), targetParent, EntityStatus.IN_REVIEW);
    deployTermGateWorkflow(fixture.moved(), List.of("parent", "glossary"), true);

    HttpResponse<String> response = moveTerm(fixture.moved(), "glossaryTerm", targetParent);

    assertEquals(202, response.statusCode(), response.body());
    String requestId = response.headers().firstValue(PENDING_CHANGE_HEADER).orElseThrow();
    assertEquals(List.of("glossary", "parent"), changedFields(changeRequest(requestId)));
    Task task = awaitRequestTask(requestId, fixture.moved().getFullyQualifiedName());
    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                resolveChanges(
                    task, TaskResolutionType.Approved, approve("parent"), reject("glossary")));
    assertEquals(409, refused.getStatusCode(), refused.getMessage());

    GlossaryTerm unchanged = termById(fixture.moved());
    assertEquals(fixture.moved().getFullyQualifiedName(), unchanged.getFullyQualifiedName());
    assertEquals(fixture.moved().getGlossary().getId(), unchanged.getGlossary().getId());
    assertEquals(
        fixture.grandchild().getFullyQualifiedName(),
        termById(fixture.grandchild()).getFullyQualifiedName());
  }

  /**
   * An approval whose only candidate is the requester goes to the admins when the node asks for
   * them, and never to the requester. Row "Enforce": the edit is held as a change request, which an
   * admin then approves. Row "Default": the workflow runs after the edit is published, so it is not
   * reviewing a change request.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"Enforce", "Default"})
  void test_changeRequestWithNoOtherReviewerGoesToAdminsWhenTheNodeAsks(
      String approvalMode, TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    boolean enforce = "Enforce".equals(approvalMode);
    // Owned only by the requester and without reviewers: the requester can never review it.
    Glossary glossary =
        admin
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("adminFallback" + approvalMode))
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withOwners(List.of(SharedEntities.get().USER2_REF)));
    String workflowName = "adminFallback" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                hookWorkflowJson(
                    workflowName,
                    "glossary",
                    glossary.getFullyQualifiedName(),
                    List.of("description")));
    ((ObjectNode) workflow.at("/trigger/config")).put("approvalMode", approvalMode);
    ((ObjectNode) workflow.at("/nodes/1/config/assignees"))
        .put("emptyAssigneeStrategy", "assignAdmins");
    createWorkflow(workflow, workflowName);

    String requestId = null;
    Task task;
    if (enforce) {
      requestId = submitDescription(glossary, "reviewed by an admin");
      task = awaitRequestTask(requestId, glossary);
    } else {
      SdkClients.user2Client()
          .glossaries()
          .patch(
              glossary.getId().toString(),
              MAPPER.readTree(
                  "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"edited by its owner\"}]"));
      UUID adminId = admin.users().getByName("admin").getId();
      task = awaitOpenApprovalTaskAssignedTo(admin, glossary.getFullyQualifiedName(), adminId);
    }
    Set<String> assignees =
        task.getAssignees().stream().map(EntityReference::getName).collect(Collectors.toSet());
    assertTrue(assignees.contains("admin"), "admins review it: " + assignees);
    assertFalse(
        assignees.contains(SharedEntities.get().USER2.getName()),
        "never its requester: " + assignees);

    if (enforce) {
      admin
          .tasks()
          .resolve(
              task.getId().toString(),
              new ResolveTask().withResolutionType(TaskResolutionType.Approved));
      awaitRequestStatus(requestId, "Applied");
      assertEquals("reviewed by an admin", currentDescriptionOf(glossary));
    }
  }

  @Test
  void test_partialApprovalRefusesASelectionThatDecidesNothingOrUnknownChanges(TestNamespace ns)
      throws Exception {
    Glossary glossary = twoFieldGatedGlossary(ns, "partialInvalid");
    String requestId = submit(glossary, descriptionAndDisplayName("text", "name"));
    Task task = awaitRequestTask(requestId, glossary);

    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> resolveChanges(task, TaskResolutionType.Approved, approve("owners")))
            .getStatusCode());
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () ->
                    resolveChanges(
                        task,
                        TaskResolutionType.Approved,
                        approve("description"),
                        approve("description")))
            .getStatusCode());
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> resolveChanges(task, TaskResolutionType.Rejected, reject("description")))
            .getStatusCode());
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> resolveChanges(task, TaskResolutionType.Rejected, approve("description")))
            .getStatusCode());
    // Without partial decisions, an approval step decides every change at once.
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> resolveChanges(task, TaskResolutionType.Approved, approve("displayName")))
            .getStatusCode());
    assertEquals("Pending", changeRequest(requestId).get("status").asText());
    assertEquals(task.getId(), awaitRequestTask(requestId, glossary).getId());
  }

  @Test
  void test_partialRejectionDropsTheChangeAndKeepsTheRestPending(TestNamespace ns)
      throws Exception {
    Glossary glossary =
        partialDecisionGlossary(ns, "partialRejectLoop", 1, List.of("description", "displayName"));
    String requestId = submit(glossary, descriptionAndDisplayName("rejected text", "kept name"));
    Task task = awaitRequestTask(requestId, glossary);

    resolveChanges(task, TaskResolutionType.Rejected, reject("description"));

    await("description of " + requestId + " rejected")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals("Rejected", outcomeOf(requestId, "description")));
    assertEquals("Pending", changeRequest(requestId).get("status").asText());
    assertEquals(task.getId(), awaitRequestTask(requestId, glossary).getId());

    resolveChanges(task, TaskResolutionType.Approved, approve("displayName"));

    awaitRequestStatus(requestId, "Applied");
    Glossary after = glossaryById(glossary);
    assertEquals("kept name", after.getDisplayName());
    assertEquals(PUBLISHED_DESCRIPTION, after.getDescription());
  }

  @Test
  void test_partlyApprovedRequestPublishesTheTagAndKeepsTheDescriptionOnTheSameTask(
      TestNamespace ns) throws Exception {
    Glossary glossary = partialDecisionGlossary(ns, "partial", 1, List.of("description", "tags"));
    String requestId =
        submit(
            glossary,
            """
        [{"op":"replace","path":"/description","value":"kept description"},
         {"op":"add","path":"/tags","value":[{"tagFQN":"PII.Sensitive","source":"Classification","labelType":"Manual","state":"Confirmed"}]}]
        """);
    Task task = awaitRequestTask(requestId, glossary);

    resolveChanges(task, TaskResolutionType.Approved, approve("tags").withKey("PII.Sensitive"));

    await("tag of " + requestId + " published")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals("Applied", outcomeOf(requestId, "tags")));
    assertTrue(
        SdkClients.adminClient()
            .glossaries()
            .get(glossary.getId().toString(), "tags")
            .getTags()
            .stream()
            .anyMatch(tag -> "PII.Sensitive".equals(tag.getTagFQN())));
    assertEquals(PUBLISHED_DESCRIPTION, currentDescriptionOf(glossary));
    JsonNode request = changeRequest(requestId);
    assertEquals("Pending", request.get("status").asText());
    assertEquals(1, request.get("activeRevisionNumber").asInt());
    assertEquals("Pending", outcomeOf(requestId, "description"));
    assertTrue(eventTypes(requestHistory(requestId, "events")).contains("PartiallyApplied"));
    Task same = awaitRequestTask(requestId, glossary);
    assertEquals(task.getId(), same.getId());

    resolveChanges(same, TaskResolutionType.Approved, approve("description"));

    awaitRequestStatus(requestId, "Applied");
    assertEquals("kept description", currentDescriptionOf(glossary));
    assertEquals(1, requestHistory(requestId, "revisions").size());
  }

  @Test
  void test_rejectedChangeOfAPartlyApprovedRequestIsDropped(TestNamespace ns) throws Exception {
    Glossary glossary = twoFieldGatedGlossary(ns, "partialReject");
    String requestId =
        submit(glossary, descriptionAndDisplayName("rejected text", "approved name"));
    Task task = awaitRequestTask(requestId, glossary);

    resolveChanges(
        task, TaskResolutionType.Approved, approve("displayName"), reject("description"));

    awaitRequestStatus(requestId, "Applied");
    Glossary after = glossaryById(glossary);
    assertEquals("approved name", after.getDisplayName());
    assertEquals(PUBLISHED_DESCRIPTION, after.getDescription());
    assertEquals(1, changeRequest(requestId).get("activeRevisionNumber").asInt());
  }

  @Test
  void test_requestWhoseOnlyChangeReviewersCannotAgreeOnEndsRejected(TestNamespace ns)
      throws Exception {
    Glossary glossary = partialDecisionGlossary(ns, "partialDisputeAll", 2, List.of("description"));
    String requestId = submitDescription(glossary, "disputed text");
    Task task = awaitRequestTask(requestId, glossary);

    resolveChanges(
        SdkClients.user1Client(), task, TaskResolutionType.Approved, approve("description"));
    resolveChanges(
        SdkClients.user3Client(), task, TaskResolutionType.Rejected, reject("description"));

    awaitRequestStatus(requestId, "Rejected");
    assertEquals("NotAgreed", outcomeOf(requestId, "description"));
    assertEquals(PUBLISHED_DESCRIPTION, currentDescriptionOf(glossary));
    awaitTaskClosed(glossary, task);
  }

  @Test
  void test_reviewerCanApproveTheChangesASupersededChangeDoesNotTouch(TestNamespace ns)
      throws Exception {
    Glossary glossary =
        partialDecisionGlossary(ns, "partialConflict", 1, List.of("description", "displayName"));
    String requestId = submit(glossary, descriptionAndDisplayName("stale text", "approved name"));
    Task task = awaitRequestTask(requestId, glossary);
    patchEntityAs(
        SdkClients.ingestionBotClient(), glossary, descriptionPatch("ingested description"));
    await("description of " + requestId + " superseded")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals("Superseded", outcomeOf(requestId, "description")));

    resolveChanges(task, TaskResolutionType.Approved, approve("displayName"));

    awaitRequestStatus(requestId, "Applied");
    assertEquals(1, changeRequest(requestId).get("activeRevisionNumber").asInt());
    assertEquals("approved name", glossaryById(glossary).getDisplayName());
    assertEquals("ingested description", currentDescriptionOf(glossary));
    awaitTaskClosed(glossary, task);
  }

  /**
   * A run records each approval step it decided, with who decided it: one row per way a step is
   * decided. The rows hold their glossary's own gate, so the runs read are this row's alone.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "a reviewer approves one held change and rejects the next",
        "an approval that needs two votes",
        "a change request approved only in part",
        "a change request that counts votes from two reviewers",
        "an administrator who publishes without review",
        "an approval the workflow gives itself without storing its steps"
      })
  void test_runRecordsWhoApprovedAndWhoRejectedEachHeldChange(String run, TestNamespace ns)
      throws Exception {
    RecordedRun recorded =
        switch (run) {
          case "a reviewer approves one held change and rejects the next" -> approvedThenRejected(
              ns);
          case "an approval that needs two votes" -> approvedByTwoVotes(ns);
          case "a change request approved only in part" -> approvedOnlyInPart(ns);
          case "a change request that counts votes from two reviewers" -> countedVotes(ns);
          case "an administrator who publishes without review" -> publishedByOverride(ns);
          case "an approval the workflow gives itself without storing its steps" -> approvedWithoutAssignees(
              ns);
          default -> throw new IllegalArgumentException("No run named " + run);
        };

    List<ApprovalOutcome> outcomes =
        awaitRecordedApprovals(recorded.glossary(), recorded.expected().size());
    if (recorded.onlyThose()) {
      assertEquals(recorded.expected().size(), outcomes.size());
    }
    for (int i = 0; i < recorded.expected().size(); i++) {
      Recorded expected = recorded.expected().get(i);
      ApprovalOutcome outcome = outcomes.get(i);
      assertEquals(expected.decision(), outcome.getDecision());
      assertEquals(expected.decidedBy(), Set.copyOf(outcome.getDecidedBy()));
      if (expected.checksReason()) {
        assertEquals(expected.reason(), outcome.getAutomaticReason());
      }
    }
  }

  /** The approval steps a row's runs must record, in the order they are decided. */
  private record RecordedRun(Glossary glossary, List<Recorded> expected, boolean onlyThose) {}

  private record Recorded(
      ApprovalOutcomeDecision decision,
      Set<String> decidedBy,
      boolean checksReason,
      AutomaticApprovalReason reason) {}

  private RecordedRun approvedThenRejected(TestNamespace ns) throws Exception {
    Glossary glossary = createReviewedGlossary(ns, "outcomeVoted");
    deployDescriptionGate(glossary, 1, true);
    String reviewer = SharedEntities.get().USER1.getName();

    approve(awaitRequestTask(submitDescription(glossary, "approved text"), glossary));
    // The next edit opens a new change request only once this one is applied.
    List<ApprovalOutcome> approved = awaitRecordedApprovals(glossary, 1);
    assertEquals(ApprovalOutcomeDecision.APPROVED, approved.get(0).getDecision());
    assertEquals(List.of(reviewer), approved.get(0).getDecidedBy());
    assertNull(approved.get(0).getAutomaticReason());

    Task task = awaitRequestTask(submitDescription(glossary, "rejected text"), glossary);
    SdkClients.user1Client()
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Rejected));
    return new RecordedRun(
        glossary,
        List.of(
            new Recorded(ApprovalOutcomeDecision.APPROVED, Set.of(reviewer), true, null),
            new Recorded(ApprovalOutcomeDecision.REJECTED, Set.of(reviewer), false, null)),
        false);
  }

  private RecordedRun approvedByTwoVotes(TestNamespace ns) throws Exception {
    SharedEntities shared = SharedEntities.get();
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("outcomeTwoVotes"))
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withOwners(List.of(shared.USER2_REF))
                    .withReviewers(List.of(shared.USER1_REF, shared.USER3_REF)));
    deployDescriptionGate(glossary, 2, true);
    Task task = awaitRequestTask(submitDescription(glossary, "agreed text"), glossary);

    for (OpenMetadataClient voter : List.of(SdkClients.user1Client(), SdkClients.user3Client())) {
      voter
          .tasks()
          .resolve(
              task.getId().toString(),
              new ResolveTask().withResolutionType(TaskResolutionType.Approved));
    }
    // The first vote leaves the step one vote short, so its completion is refused and records
    // nothing; only the vote that decides the step is recorded.
    return new RecordedRun(
        glossary,
        List.of(
            new Recorded(
                ApprovalOutcomeDecision.APPROVED,
                Set.of(shared.USER1.getName(), shared.USER3.getName()),
                false,
                null)),
        true);
  }

  private RecordedRun approvedOnlyInPart(TestNamespace ns) throws Exception {
    Glossary glossary =
        partialDecisionGlossary(ns, "outcomePartial", 1, List.of("description", "displayName"));
    Task task =
        awaitRequestTask(
            submit(glossary, descriptionAndDisplayName("kept text", "dropped name")), glossary);

    resolveChanges(task, TaskResolutionType.Approved, approve("description"));
    resolveChanges(task, TaskResolutionType.Rejected, reject("displayName"));
    return new RecordedRun(
        glossary,
        List.of(
            new Recorded(
                ApprovalOutcomeDecision.PARTIALLY_APPROVED,
                Set.of(SharedEntities.get().USER1.getName()),
                false,
                null)),
        false);
  }

  private RecordedRun countedVotes(TestNamespace ns) throws Exception {
    SharedEntities shared = SharedEntities.get();
    Glossary glossary =
        partialDecisionGlossary(ns, "outcomeCountedVotes", 2, List.of("description"));
    Task task = awaitRequestTask(submitDescription(glossary, "agreed text"), glossary);

    resolveChanges(
        SdkClients.user1Client(), task, TaskResolutionType.Approved, approve("description"));
    resolveChanges(
        SdkClients.user3Client(), task, TaskResolutionType.Approved, approve("description"));
    return new RecordedRun(
        glossary,
        List.of(
            new Recorded(
                ApprovalOutcomeDecision.APPROVED,
                Set.of(shared.USER1.getName(), shared.USER3.getName()),
                false,
                null)),
        false);
  }

  private RecordedRun publishedByOverride(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "outcomeOverride");
    String requestId = submitDescription(glossary, "published by override");
    awaitRequestTask(requestId, glossary);

    override(SdkClients.adminClient(), requestId, 1, "urgent fix");
    return new RecordedRun(
        glossary,
        List.of(new Recorded(ApprovalOutcomeDecision.OVERRIDDEN, Set.of("admin"), false, null)),
        false);
  }

  private RecordedRun approvedWithoutAssignees(TestNamespace ns) throws Exception {
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("outcomeAutomatic"))
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withOwners(List.of(SharedEntities.get().USER2_REF)));
    deployDescriptionGate(glossary, 1, false);

    patchEntityAs(SdkClients.user2Client(), glossary, descriptionPatch("unreviewed text"));
    return new RecordedRun(
        glossary,
        List.of(
            new Recorded(
                ApprovalOutcomeDecision.APPROVED,
                Set.of(),
                true,
                AutomaticApprovalReason.NO_ASSIGNEES)),
        false);
  }

  @Test
  void test_twoReviewersMustAgreeOnAChangeBeforeItIsPublished(TestNamespace ns) throws Exception {
    Glossary glossary =
        partialDecisionGlossary(ns, "partialTwo", 2, List.of("description", "displayName"));
    String requestId = submit(glossary, descriptionAndDisplayName("dropped text", "agreed name"));
    Task task = awaitRequestTask(requestId, glossary);

    resolveChanges(
        SdkClients.user1Client(), task, TaskResolutionType.Approved, approve("displayName"));
    assertEquals("Pending", outcomeOf(requestId, "displayName"));
    assertEquals("published name", glossaryById(glossary).getDisplayName());

    resolveChanges(
        SdkClients.user3Client(), task, TaskResolutionType.Approved, approve("displayName"));
    await("display name of " + requestId + " published")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals("agreed name", glossaryById(glossary).getDisplayName()));
    assertEquals(task.getId(), awaitRequestTask(requestId, glossary).getId());

    resolveChanges(
        SdkClients.user1Client(), task, TaskResolutionType.Rejected, reject("description"));
    assertEquals("Pending", outcomeOf(requestId, "description"));
    resolveChanges(
        SdkClients.user3Client(), task, TaskResolutionType.Rejected, reject("description"));

    awaitRequestStatus(requestId, "Applied");
    assertEquals(PUBLISHED_DESCRIPTION, currentDescriptionOf(glossary));
    assertEquals(4, requestHistory(requestId, "decisions").size());
  }
}
