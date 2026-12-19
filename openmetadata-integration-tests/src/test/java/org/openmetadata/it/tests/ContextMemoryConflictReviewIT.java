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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.context.CreateContextMemory;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.tasks.Payload;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.ComparedMemory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MemoryConflictReviewResolution;
import org.openmetadata.schema.type.TaskAvailableTransition;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.sdk.services.context.ContextMemoryService;
import org.openmetadata.service.Entity;

/**
 * A Draft memory with disputes opens a review task whose decision supersedes or rejects
 * (ADR:2026-10-13-a-memory-conflict-opens-a-review-task-and-approving-it-supersedes-the-disputed-memory).
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class ContextMemoryConflictReviewIT {

  private static final String HOLD_FOR_REVIEW =
      """
      [{"op":"replace","path":"/entityStatus","value":"Draft"},
       {"op":"add","path":"/statusReason","value":"contradicts: the order threshold differs"},
       {"op":"add","path":"/disputes","value":[{"memory":{"id":"%s","type":"contextMemory"},\
      "reason":"%s"}]}]""";

  private static final String HOLD_FOR_REVIEW_DETECTED_AT =
      """
      [{"op":"replace","path":"/entityStatus","value":"Draft"},
       {"op":"add","path":"/disputes","value":[{"memory":{"id":"%s","type":"contextMemory"},\
      "reason":"%s","detectedAt":1700000000000}]}]""";

  private static final String THRESHOLD_REASON = "Five orders against three orders";

  @Test
  void aDisputedMemoryInReviewOpensOneTaskForTheOwnersOfBothMemories(TestNamespace ns) {
    Conflict conflict = conflict(ns, "open");

    Task task = openTask(conflict.reviewed());

    assertEquals(TaskEntityType.MemoryConflictReview, task.getType());
    assertEquals(TaskCategory.Review, task.getCategory());
    assertEquals(conflict.reviewed().getId(), task.getAbout().getId());
    assertEquals(Set.of("approve", "reject"), transitionIds(task));
    Map<?, ?> payload = JsonUtils.convertValue(task.getPayload(), Map.class);
    Map<?, ?> dispute = (Map<?, ?>) ((List<?>) payload.get("disputes")).getFirst();
    assertEquals(
        conflict.disputed().getId().toString(), ((Map<?, ?>) dispute.get("memory")).get("id"));
    assertEquals(
        conflict.disputed().getTitle(),
        conflict.reviewed().getDisputes().getFirst().getMemory().getDisplayName(),
        "a stored memory reference reads as the memory's title");
    Set<String> assignees = names(task.getAssignees());
    assertTrue(assignees.contains(shared().USER2.getName()), "owner of the reviewed memory");
    assertTrue(assignees.contains(shared().USER3.getName()), "owner of the disputed memory");

    admin()
        .patch(
            idOf(conflict.reviewed()),
            JsonUtils.readTree(
                """
                [{"op":"replace","path":"/answer","value":"At least three completed orders."}]"""));

    assertEquals(
        1, openTasks(conflict.reviewed()).size(), "an edit in review opens no second task");
  }

  /** Every user may read tasks, while a memory may be Private: the task holds references only. */
  @Test
  void theTaskSaysNothingEitherMemoryHolds(TestNamespace ns) {
    Conflict conflict = conflict(ns, "private");

    Task task = openTask(conflict.reviewed());

    String json = JsonUtils.pojoToJson(task);
    assertEquals("Review conflicting memory", task.getDisplayName());
    assertNotEquals(conflict.reviewed().getTitle(), task.getAbout().getDisplayName());
    for (ContextMemory memory : List.of(conflict.reviewed(), conflict.disputed())) {
      assertFalse(json.contains(memory.getAnswer()), "the task says " + memory.getAnswer());
    }
    assertFalse(json.contains(THRESHOLD_REASON), "the task says why they conflict");
    Map<?, ?> dispute =
        (Map<?, ?>)
            ((List<?>) JsonUtils.convertValue(task.getPayload(), Map.class).get("disputes"))
                .getFirst();
    assertFalse(
        ((Map<?, ?>) dispute.get("memory")).containsKey("displayName"),
        "a stored dispute reference carries the disputed memory's title");
  }

  @Test
  void changingWhoOwnsAMemoryInReviewReassignsItsTask(TestNamespace ns) {
    Conflict conflict = conflict(ns, "reassign");
    Task task = openTask(conflict.reviewed());

    admin()
        .patch(
            idOf(conflict.reviewed()),
            JsonUtils.readTree(
                """
                [{"op":"replace","path":"/owners","value":[{"id":"%s","type":"user"}]}]"""
                    .formatted(shared().USER1.getId())));

    Task reassigned = openTask(conflict.reviewed());
    assertEquals(task.getId(), reassigned.getId(), "the open task is rewritten, not replaced");
    Set<String> assignees = names(reassigned.getAssignees());
    assertTrue(assignees.contains(shared().USER1.getName()), "the memory's new owner");
    assertFalse(assignees.contains(shared().USER2.getName()), "its previous owner");
    assertTrue(assignees.contains(shared().USER3.getName()), "the disputed memory's owner");
  }

  @Test
  void aConflictReviewCannotBeEditedOrDismissedWhileItsMemoryIsInReview(TestNamespace ns) {
    Conflict conflict = conflict(ns, "locked");
    Task task = openTask(conflict.reviewed());

    InvalidRequestException edited =
        assertThrows(
            InvalidRequestException.class,
            () ->
                SdkClients.adminClient()
                    .tasks()
                    .patch(
                        task.getId(),
                        JsonUtils.readTree(
                            """
                            [{"op":"replace","path":"/description","value":"Supersede the other one"}]""")));
    InvalidRequestException dismissed =
        assertThrows(
            InvalidRequestException.class,
            () -> SdkClients.adminClient().tasks().close(task.getId().toString()));

    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.adminClient()
                .tasks()
                .resolve(
                    task.getId().toString(),
                    new ResolveTask().withResolutionType(TaskResolutionType.Cancelled)));

    for (Map<String, String> delete :
        List.of(Map.<String, String>of(), Map.of("hardDelete", "true"))) {
      assertThrows(
          InvalidRequestException.class,
          () -> SdkClients.adminClient().tasks().delete(task.getId().toString(), delete));
    }

    assertTrue(edited.getMessage().contains("opened and kept by the server"));
    assertTrue(dismissed.getMessage().contains("Approve or reject this memory conflict review"));
    assertEquals(task.getId(), openTask(conflict.reviewed()).getId());
  }

  @Test
  void approvingSupersedesTheDisputedMemoryWithTheReviewedOne(TestNamespace ns) {
    Conflict conflict = conflict(ns, "approve");
    Task task = openTask(conflict.reviewed());

    Task resolved = resolve(SdkClients.adminClient(), task, "approve", TaskResolutionType.Approved);

    assertEquals(TaskEntityStatus.Approved, resolved.getStatus());
    assertFalse(
        statusesOf(task).contains(TaskEntityStatus.Cancelled.value()),
        "the decision's own writes did not close the task it resolves");
    ContextMemory approved = admin().get(idOf(conflict.reviewed()));
    assertEquals(ContextMemoryStatus.APPROVED, approved.getEntityStatus());
    assertTrue(listOrEmpty(approved.getDisputes()).isEmpty(), "approval releases the disputes");
    ContextMemory superseded = admin().get(idOf(conflict.disputed()));
    assertEquals(ContextMemoryStatus.SUPERSEDED, superseded.getEntityStatus());
    assertEquals(conflict.reviewed().getId(), superseded.getSupersededBy().getId());
    assertEquals(conflict.reviewed().getTitle(), superseded.getSupersededBy().getDisplayName());
    assertTrue(superseded.getStatusReason().contains(conflict.reviewed().getTitle()));
    assertTrue(openTasks(conflict.reviewed()).isEmpty());
  }

  /**
   * Two values disputing one Approved value: approving the first supersedes it, so approving the
   * second is refused until its review disputes the first, and then supersedes it. Never two
   * values of one fact Approved side by side.
   */
  @Test
  void approvingASecondValueOfAReplacedFactWeighsTheValueThatReplacedItFirst(TestNamespace ns) {
    Conflict first = conflict(ns, "chain-eight");
    ContextMemory second = pending(ns, "chain-seven", shared().USER2_REF);
    ContextMemory heldSecond =
        admin()
            .patch(
                idOf(second),
                JsonUtils.readTree(
                    HOLD_FOR_REVIEW.formatted(first.disputed().getId(), THRESHOLD_REASON)));
    Task secondTask = openTask(heldSecond);
    resolve(
        SdkClients.adminClient(),
        openTask(first.reviewed()),
        "approve",
        TaskResolutionType.Approved);

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                resolve(
                    SdkClients.adminClient(), secondTask, "approve", TaskResolutionType.Approved));

    assertTrue(refused.getMessage().contains("Another decision replaced"), refused.getMessage());
    assertEquals(412, refused.getStatusCode());
    ContextMemory repointed = admin().get(idOf(heldSecond));
    assertEquals(ContextMemoryStatus.DRAFT, repointed.getEntityStatus());
    assertEquals(
        List.of(first.reviewed().getId()),
        listOrEmpty(repointed.getDisputes()).stream()
            .map(dispute -> dispute.getMemory().getId())
            .toList());
    assertEquals(secondTask.getId(), openTask(heldSecond).getId(), "the same review stays open");

    resolve(SdkClients.adminClient(), secondTask, "approve", TaskResolutionType.Approved);

    assertEquals(ContextMemoryStatus.APPROVED, admin().get(idOf(heldSecond)).getEntityStatus());
    ContextMemory replaced = admin().get(idOf(first.reviewed()));
    assertEquals(ContextMemoryStatus.SUPERSEDED, replaced.getEntityStatus());
    assertEquals(heldSecond.getId(), replaced.getSupersededBy().getId());
  }

  /**
   * Two values of one table's fact: the second review is pointed at the first once approved, also
   * when its owner, no admin, decides it.
   */
  @Test
  void aReviewOfAnAnchoredValueIsPointedAtTheValueThatReplacedItsDispute(TestNamespace ns) {
    EntityReference table = anchor(ns);
    ContextMemory original =
        admin().create(memory(ns, "anchored-five", shared().USER3_REF).withPrimaryEntity(table));
    ContextMemory first = heldAgainst(ns, "anchored-eight", table, original);
    ContextMemory second = heldAgainst(ns, "anchored-seven", table, original);
    resolve(SdkClients.adminClient(), openTask(first), "approve", TaskResolutionType.Approved);

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                resolve(
                    SdkClients.user2Client(),
                    openTask(second),
                    "approve",
                    TaskResolutionType.Approved));

    assertEquals(412, refused.getStatusCode());
    assertTrue(
        refused.getMessage().contains("the review now disputes the memory that replaced it"),
        refused.getMessage());
    assertEquals(List.of(first.getId()), disputedIds(admin().get(idOf(second))));
  }

  /**
   * A value on another table can replace a review's dispute: the resolver reads it, so the review
   * is pointed at it, and its readers see it named whether or not they may open it.
   */
  @Test
  void aReviewIsPointedAtAValueOnAnotherAnchorItsResolverCanRead(TestNamespace ns) {
    EntityReference table = anchor(ns);
    EntityReference otherTable = anchor(ns);
    ContextMemory original =
        admin().create(memory(ns, "other-five", shared().USER3_REF).withPrimaryEntity(table));
    ContextMemory elsewhere = heldAgainst(ns, "other-eight", otherTable, original);
    ContextMemory second = heldAgainst(ns, "other-seven", table, original);
    resolve(SdkClients.adminClient(), openTask(elsewhere), "approve", TaskResolutionType.Approved);

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                resolve(
                    SdkClients.adminClient(),
                    openTask(second),
                    "approve",
                    TaskResolutionType.Approved));

    assertEquals(412, refused.getStatusCode());
    assertTrue(
        refused.getMessage().contains("the review now disputes the memory that replaced it"),
        refused.getMessage());
    assertEquals(List.of(elsewhere.getId()), disputedIds(admin().get(idOf(second))));
  }

  /**
   * A replacement deleted since is no end to the chain: it was replaced in turn, and the review is
   * pointed at the value holding the claim now rather than approved next to it.
   */
  @Test
  void aReviewIsPointedPastADeletedReplacementToTheValueHoldingTheClaim(TestNamespace ns) {
    EntityReference table = anchor(ns);
    ContextMemory original =
        admin().create(memory(ns, "past-five", shared().USER3_REF).withPrimaryEntity(table));
    ContextMemory eight = heldAgainst(ns, "past-eight", table, original);
    ContextMemory seven = heldAgainst(ns, "past-seven", table, original);
    resolve(SdkClients.adminClient(), openTask(eight), "approve", TaskResolutionType.Approved);
    ContextMemory nine = heldAgainst(ns, "past-nine", table, admin().get(idOf(eight)));
    resolve(SdkClients.adminClient(), openTask(nine), "approve", TaskResolutionType.Approved);
    admin().delete(idOf(eight));

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                resolve(
                    SdkClients.adminClient(),
                    openTask(seven),
                    "approve",
                    TaskResolutionType.Approved));

    assertEquals(412, refused.getStatusCode());
    assertEquals(List.of(nine.getId()), disputedIds(admin().get(idOf(seven))));
    assertEquals(ContextMemoryStatus.DRAFT, admin().get(idOf(seven)).getEntityStatus());
  }

  /**
   * Deleting the original after another decision replaced it takes nothing back: the review is
   * pointed at the value that replaced it rather than approved next to it.
   */
  @Test
  void aReviewIsPointedPastADeletedOriginalToTheValueThatReplacedIt(TestNamespace ns) {
    EntityReference table = anchor(ns);
    ContextMemory original =
        admin().create(memory(ns, "gone-five", shared().USER3_REF).withPrimaryEntity(table));
    ContextMemory eight = heldAgainst(ns, "gone-eight", table, original);
    ContextMemory seven = heldAgainst(ns, "gone-seven", table, original);
    Task sevenReview = openTask(seven);
    resolve(SdkClients.adminClient(), openTask(eight), "approve", TaskResolutionType.Approved);
    admin().delete(idOf(original));

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                resolve(
                    SdkClients.adminClient(), sevenReview, "approve", TaskResolutionType.Approved));

    assertEquals(412, refused.getStatusCode());
    assertEquals(List.of(eight.getId()), disputedIds(admin().get(idOf(seven))));
    assertEquals(ContextMemoryStatus.DRAFT, admin().get(idOf(seven)).getEntityStatus());
    assertEquals(ContextMemoryStatus.APPROVED, admin().get(idOf(eight)).getEntityStatus());
  }

  /**
   * The re-pointed dispute is written as the person deciding: one who may not read the value that
   * replaced the disputed memory is refused, and nothing is written.
   */
  @Test
  void aResolverWhoCannotReadTheReplacingValueIsRefusedWithoutAWrite(TestNamespace ns) {
    EntityReference table = anchor(ns);
    ContextMemory original =
        admin().create(memory(ns, "hidden-five", shared().USER3_REF).withPrimaryEntity(table));
    ContextMemory hidden =
        admin()
            .create(
                memory(ns, "hidden-eight", shared().USER1_REF)
                    .withShareConfig(
                        new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE))
                    .withEntityStatus(ContextMemoryStatus.UNPROCESSED));
    ContextMemory heldHidden =
        admin()
            .patch(
                idOf(hidden),
                JsonUtils.readTree(HOLD_FOR_REVIEW.formatted(original.getId(), THRESHOLD_REASON)));
    ContextMemory second = heldAgainst(ns, "hidden-seven", table, original);
    resolve(SdkClients.adminClient(), openTask(heldHidden), "approve", TaskResolutionType.Approved);

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                resolve(
                    SdkClients.user2Client(),
                    openTask(second),
                    "approve",
                    TaskResolutionType.Approved));

    assertEquals(412, refused.getStatusCode());
    assertTrue(
        refused.getMessage().contains("with one this review cannot name"), refused.getMessage());
    assertEquals(List.of(original.getId()), disputedIds(admin().get(idOf(second))));
    assertEquals(ContextMemoryStatus.DRAFT, admin().get(idOf(second)).getEntityStatus());
  }

  private static EntityReference anchor(TestNamespace ns) {
    Table table = ShortStackFactory.table(ns);
    return new EntityReference().withId(table.getId()).withType(Entity.TABLE);
  }

  /** A pending value on {@code anchor} held for review against {@code disputed}. */
  private static ContextMemory heldAgainst(
      TestNamespace ns, String name, EntityReference anchor, ContextMemory disputed) {
    ContextMemory pending =
        admin()
            .create(
                memory(ns, name, shared().USER2_REF)
                    .withPrimaryEntity(anchor)
                    .withEntityStatus(ContextMemoryStatus.UNPROCESSED));
    return admin()
        .patch(
            idOf(pending),
            JsonUtils.readTree(HOLD_FOR_REVIEW.formatted(disputed.getId(), THRESHOLD_REASON)));
  }

  private static List<UUID> disputedIds(ContextMemory memory) {
    return listOrEmpty(memory.getDisputes()).stream()
        .map(dispute -> dispute.getMemory().getId())
        .toList();
  }

  @Test
  void rejectingRejectsTheReviewedMemoryAndKeepsTheDisputedOne(TestNamespace ns) {
    Conflict conflict = conflict(ns, "reject");
    Task task = openTask(conflict.reviewed());

    Task resolved =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withTransitionId("reject")
                    .withResolutionType(TaskResolutionType.Rejected)
                    .withComment("Customers count from the first order"));

    assertEquals(TaskEntityStatus.Rejected, resolved.getStatus());
    ContextMemory rejected = admin().get(idOf(conflict.reviewed()));
    assertEquals(ContextMemoryStatus.REJECTED, rejected.getEntityStatus());
    assertEquals(
        "Rejected in conflict review: Customers count from the first order",
        rejected.getStatusReason());
    assertEquals(
        ContextMemoryStatus.APPROVED, admin().get(idOf(conflict.disputed())).getEntityStatus());
  }

  @Test
  void leavingReviewOutsideTheTaskClosesIt(TestNamespace ns) {
    Conflict conflict = conflict(ns, "requeue");
    Task task = openTask(conflict.reviewed());

    admin()
        .patch(
            idOf(conflict.reviewed()),
            JsonUtils.readTree(
                """
                [{"op":"replace","path":"/entityStatus","value":"Unprocessed"}]"""));

    assertTrue(openTasks(conflict.reviewed()).isEmpty());
    Task closed = SdkClients.adminClient().tasks().get(task.getId().toString());
    assertEquals(TaskEntityStatus.Cancelled, closed.getStatus());
    assertTrue(listOrEmpty(admin().get(idOf(conflict.reviewed())).getDisputes()).isEmpty());
  }

  /**
   * A memory a person deleted is not archived with its sources, so no restore brings it back: a
   * review disputing it is decided without it, and the deleted memory is left as it is.
   */
  @Test
  void aReviewIsDecidedWithoutADisputedMemoryAPersonDeleted(TestNamespace ns) {
    Conflict conflict = conflict(ns, "person-deleted");
    Task task = openTask(conflict.reviewed());
    admin().delete(idOf(conflict.disputed()));

    Task resolved = resolve(SdkClients.adminClient(), task, "approve", TaskResolutionType.Approved);

    assertEquals(TaskEntityStatus.Approved, resolved.getStatus());
    assertEquals(
        ContextMemoryStatus.APPROVED, admin().get(idOf(conflict.reviewed())).getEntityStatus());
  }

  /** Only the open review guards its memory: the one the delete cancelled stays deletable. */
  @Test
  void deletingAMemoryInReviewClosesItsTaskAndRestoringItReopensOne(TestNamespace ns) {
    Conflict conflict = conflict(ns, "deleted");
    Task task = openTask(conflict.reviewed());

    admin().delete(idOf(conflict.reviewed()));

    assertEquals(
        TaskEntityStatus.Cancelled,
        SdkClients.adminClient().tasks().get(task.getId().toString()).getStatus());

    admin().restore(idOf(conflict.reviewed()));

    assertNotEquals(task.getId(), openTask(conflict.reviewed()).getId(), "a fresh review");

    SdkClients.adminClient().tasks().delete(task.getId().toString(), Map.of("hardDelete", "true"));
  }

  /**
   * The disputed memory's owner may approve, but cannot read the Private memory in review, so
   * linking the superseded memory to it fails after the approval was written. The decision's writes
   * commit together, so both memories stay as they were and the review stays open.
   */
  @Test
  void aDecisionThatFailsPartWayLeavesBothMemoriesAsTheyWere(TestNamespace ns) {
    ContextMemory disputed = admin().create(memory(ns, "partial-five", shared().USER3_REF));
    ContextMemory privateDraft =
        admin()
            .create(
                memory(ns, "partial-three", shared().USER2_REF)
                    .withEntityStatus(ContextMemoryStatus.UNPROCESSED)
                    .withShareConfig(
                        new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE)));
    ContextMemory reviewed =
        admin()
            .patch(
                idOf(privateDraft),
                JsonUtils.readTree(HOLD_FOR_REVIEW.formatted(disputed.getId(), THRESHOLD_REASON)));
    Task task = openTask(reviewed);

    assertThrows(
        OpenMetadataException.class,
        () -> resolve(SdkClients.user3Client(), task, "approve", TaskResolutionType.Approved));

    ContextMemory stillInReview = admin().get(idOf(reviewed));
    assertEquals(ContextMemoryStatus.DRAFT, stillInReview.getEntityStatus());
    assertEquals(1, listOrEmpty(stillInReview.getDisputes()).size());
    assertEquals(ContextMemoryStatus.APPROVED, admin().get(idOf(disputed)).getEntityStatus());
    assertEquals(task.getId(), openTask(reviewed).getId(), "the review stays open");

    Task approved = resolve(SdkClients.adminClient(), task, "approve", TaskResolutionType.Approved);

    assertEquals(TaskEntityStatus.Approved, approved.getStatus());
    assertEquals(ContextMemoryStatus.SUPERSEDED, admin().get(idOf(disputed)).getEntityStatus());
  }

  /** The reviewer compared the memories, then the one in review changed before they decided. */
  @Test
  void aDecisionMadeAgainstAnOutdatedComparisonWritesNothing(TestNamespace ns) {
    Conflict conflict = conflict(ns, "outdated");
    Task task = openTask(conflict.reviewed());
    ContextMemory comparedReviewed = admin().get(idOf(conflict.reviewed()));
    ContextMemory comparedDisputed = admin().get(idOf(conflict.disputed()));

    admin()
        .patch(
            idOf(conflict.reviewed()),
            JsonUtils.readTree(
                """
                [{"op":"replace","path":"/answer","value":"Customers need at least two orders."}]"""));

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () -> approveComparing(task, comparedReviewed, comparedDisputed));

    assertEquals(412, refused.getStatusCode());
    assertEquals(
        ContextMemoryStatus.DRAFT, admin().get(idOf(conflict.reviewed())).getEntityStatus());
    assertEquals(
        ContextMemoryStatus.APPROVED, admin().get(idOf(conflict.disputed())).getEntityStatus());
    assertEquals(task.getId(), openTask(conflict.reviewed()).getId(), "the review stays open");

    Task approved =
        approveComparing(
            task, admin().get(idOf(conflict.reviewed())), admin().get(idOf(conflict.disputed())));

    assertEquals(TaskEntityStatus.Approved, approved.getStatus());
  }

  @Test
  void approvingIsRefusedWhenTheDisputedMemoryChangedAfterTheConflictWasDetected(TestNamespace ns) {
    ContextMemory disputed = admin().create(memory(ns, "stale-five", shared().USER3_REF));
    ContextMemory reviewed = pending(ns, "stale-three", shared().USER2_REF);
    admin()
        .patch(
            idOf(reviewed),
            JsonUtils.readTree(
                HOLD_FOR_REVIEW_DETECTED_AT.formatted(disputed.getId(), THRESHOLD_REASON)));
    Task task = openTask(reviewed);

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () -> resolve(SdkClients.adminClient(), task, "approve", TaskResolutionType.Approved));

    assertEquals(412, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("changed after the conflict was detected"));
    assertEquals(ContextMemoryStatus.DRAFT, admin().get(idOf(reviewed)).getEntityStatus());
    assertEquals(ContextMemoryStatus.APPROVED, admin().get(idOf(disputed)).getEntityStatus());
    assertEquals(1, openTasks(reviewed).size(), "a refused decision leaves the task open");
  }

  @Test
  void approvingNeedsTheRightToSupersedeTheDisputedMemory(TestNamespace ns) {
    Conflict conflict = conflict(ns, "authority");
    Task task = openTask(conflict.reviewed());

    OpenMetadataException denied =
        assertThrows(
            OpenMetadataException.class,
            () -> resolve(SdkClients.user2Client(), task, "approve", TaskResolutionType.Approved));

    assertEquals(403, denied.getStatusCode());
    assertEquals(
        ContextMemoryStatus.APPROVED, admin().get(idOf(conflict.disputed())).getEntityStatus());
    assertEquals(
        ContextMemoryStatus.DRAFT, admin().get(idOf(conflict.reviewed())).getEntityStatus());

    Task approvedByDisputedOwner =
        resolve(SdkClients.user3Client(), task, "approve", TaskResolutionType.Approved);

    assertEquals(TaskEntityStatus.Approved, approvedByDisputedOwner.getStatus());
    assertEquals(
        ContextMemoryStatus.SUPERSEDED, admin().get(idOf(conflict.disputed())).getEntityStatus());
  }

  /** The same owner who may not supersede the disputed memory may still withdraw their own claim. */
  @Test
  void theOwnerOfTheReviewedMemoryMayRejectIt(TestNamespace ns) {
    Conflict conflict = conflict(ns, "withdraw");
    Task task = openTask(conflict.reviewed());

    Task rejected = resolve(SdkClients.user2Client(), task, "reject", TaskResolutionType.Rejected);

    assertEquals(TaskEntityStatus.Rejected, rejected.getStatus());
    assertFalse(
        openTasksAssignedTo(SdkClients.user2Client(), TaskEntityType.MemoryConflictReview)
            .containsKey(task.getId().toString()),
        "a resolved review leaves the owner's open reviews");
    assertEquals(
        ContextMemoryStatus.REJECTED, admin().get(idOf(conflict.reviewed())).getEntityStatus());
    assertEquals(
        ContextMemoryStatus.APPROVED, admin().get(idOf(conflict.disputed())).getEntityStatus());
  }

  @Test
  void anAssigneeListsTheirConflictReviewsByType(TestNamespace ns) {
    Conflict conflict = conflict(ns, "assigned");
    String taskId = openTask(conflict.reviewed()).getId().toString();

    Map<String, String> reviews =
        openTasksAssignedTo(SdkClients.user2Client(), TaskEntityType.MemoryConflictReview);

    assertEquals(TaskEntityType.MemoryConflictReview.value(), reviews.get(taskId));
    assertTrue(
        reviews.values().stream().allMatch(TaskEntityType.MemoryConflictReview.value()::equals),
        "the type filter returns conflict reviews only");
    assertFalse(
        openTasksAssignedTo(SdkClients.user2Client(), TaskEntityType.CustomTask)
            .containsKey(taskId));
    assertFalse(
        openTasksAssignedTo(SdkClients.user1Client(), TaskEntityType.MemoryConflictReview)
            .containsKey(taskId),
        "a user owning neither memory is not asked to review");
  }

  @Test
  void aConflictReviewCannotBeFiledThroughTheApi(TestNamespace ns) {
    ContextMemory memory = pending(ns, "filed", shared().USER2_REF);

    InvalidRequestException refused =
        assertThrows(
            InvalidRequestException.class,
            () ->
                SdkClients.adminClient()
                    .tasks()
                    .create(
                        new CreateTask()
                            .withName(ns.prefix("filed-review"))
                            .withCategory(TaskCategory.Review)
                            .withType(TaskEntityType.MemoryConflictReview)
                            .withAbout(
                                "<#E::contextMemory::" + memory.getFullyQualifiedName() + ">")));

    assertTrue(refused.getMessage().contains("record the conflict as disputes on the memory"));
  }

  /**
   * Not a custom task: TaskResourceIT creates and deletes a CustomTask form schema, and deleting one
   * leaves it cached, so a custom task created after that is validated against the deleted schema.
   */
  @Test
  void anotherTaskCannotBePatchedIntoAConflictReview(TestNamespace ns) {
    ContextMemory memory = pending(ns, "patched", shared().USER2_REF);
    Task other =
        SdkClients.adminClient()
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("other-review"))
                    .withCategory(TaskCategory.MetadataUpdate)
                    .withType(TaskEntityType.DescriptionUpdate)
                    .withAbout("<#E::contextMemory::" + memory.getFullyQualifiedName() + ">"));

    InvalidRequestException refused =
        assertThrows(
            InvalidRequestException.class,
            () ->
                SdkClients.adminClient()
                    .tasks()
                    .patch(
                        other.getId(),
                        JsonUtils.readTree(
                            """
                            [{"op":"replace","path":"/type","value":"MemoryConflictReview"}]""")));

    assertTrue(refused.getMessage().contains("opened and kept by the server"));
  }

  private record Conflict(ContextMemory reviewed, ContextMemory disputed) {}

  /** USER3's Approved memory is disputed by USER2's pending correction, as reconciliation does. */
  private static Conflict conflict(TestNamespace ns, String name) {
    ContextMemory disputed = admin().create(memory(ns, name + "-five", shared().USER3_REF));
    ContextMemory reviewed = pending(ns, name + "-three", shared().USER2_REF);
    ContextMemory held =
        admin()
            .patch(
                idOf(reviewed),
                JsonUtils.readTree(HOLD_FOR_REVIEW.formatted(disputed.getId(), THRESHOLD_REASON)));
    return new Conflict(held, disputed);
  }

  private static ContextMemory pending(TestNamespace ns, String name, EntityReference owner) {
    return admin()
        .create(memory(ns, name, owner).withEntityStatus(ContextMemoryStatus.UNPROCESSED));
  }

  private static CreateContextMemory memory(TestNamespace ns, String name, EntityReference owner) {
    return new CreateContextMemory()
        .withName(ns.prefix(ns.shortPrefix(name)))
        .withTitle(ns.shortPrefix(name))
        .withEntityStatus(ContextMemoryStatus.APPROVED)
        .withQuestion("Who qualifies as a customer?")
        .withAnswer("Customers need at least " + name + " orders.")
        .withOwners(List.of(owner))
        .withShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.ENTITY));
  }

  private static Task resolve(
      OpenMetadataClient client, Task task, String transitionId, TaskResolutionType resolution) {
    return client
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask().withTransitionId(transitionId).withResolutionType(resolution));
  }

  /** Approves as the compare dialog does, naming the claims the reviewer read. */
  private static Task approveComparing(Task task, ContextMemory... compared) {
    MemoryConflictReviewResolution comparison =
        new MemoryConflictReviewResolution()
            .withCompared(
                List.of(compared).stream()
                    .map(
                        memory ->
                            new ComparedMemory()
                                .withId(memory.getId())
                                .withContentUpdatedAt(
                                    memory.getLastContentUpdatedAt() == null
                                        ? memory.getUpdatedAt()
                                        : memory.getLastContentUpdatedAt()))
                    .toList());
    return SdkClients.adminClient()
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask()
                .withTransitionId("approve")
                .withResolutionType(TaskResolutionType.Approved)
                .withPayload(JsonUtils.convertValue(comparison, Payload.class)));
  }

  private static Task openTask(ContextMemory memory) {
    List<Task> open = openTasks(memory);
    assertEquals(1, open.size(), "exactly one open review task");
    assertNotNull(open.getFirst().getAssignees());
    return open.getFirst();
  }

  private static List<Task> openTasks(ContextMemory memory) {
    return SdkClients.adminClient()
        .tasks()
        .listWithFilters(
            Map.of(
                "aboutEntity", memory.getFullyQualifiedName(),
                "type", TaskEntityType.MemoryConflictReview.value(),
                "status", TaskEntityStatus.Open.value(),
                "fields", "about,assignees,availableTransitions,payload"))
        .getData()
        .stream()
        .filter(task -> memory.getId().equals(task.getAbout().getId()))
        .toList();
  }

  /** The type of each open task of {@code type} assigned to USER2, by task id. */
  private static Map<String, String> openTasksAssignedTo(
      OpenMetadataClient client, TaskEntityType type) {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("type", type.value())
            .queryParam("status", TaskEntityStatus.Open.value())
            .queryParam("limit", "1000")
            .build();
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/tasks/assigned", null, options);
    return StreamSupport.stream(JsonUtils.readTree(response).path("data").spliterator(), false)
        .collect(
            Collectors.toMap(task -> task.path("id").asText(), task -> task.path("type").asText()));
  }

  private static List<String> statusesOf(Task task) {
    return SdkClients.adminClient().tasks().getVersionList(task.getId()).getVersions().stream()
        .map(
            version ->
                JsonUtils.readTree(
                        version instanceof String json ? json : JsonUtils.pojoToJson(version))
                    .path("status")
                    .asText())
        .toList();
  }

  private static Set<String> transitionIds(Task task) {
    return listOrEmpty(task.getAvailableTransitions()).stream()
        .map(TaskAvailableTransition::getId)
        .collect(Collectors.toSet());
  }

  private static Set<String> names(List<EntityReference> references) {
    return listOrEmpty(references).stream()
        .map(EntityReference::getName)
        .collect(Collectors.toSet());
  }

  private static String idOf(ContextMemory memory) {
    return memory.getId().toString();
  }

  private static SharedEntities shared() {
    return SharedEntities.get();
  }

  private static ContextMemoryService admin() {
    return new ContextMemoryService(SdkClients.adminClient().getHttpClient());
  }
}
