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

package org.openmetadata.service.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Assignees__1.EmptyAssigneeStrategy;
import org.openmetadata.schema.jobs.BackgroundJob;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.ApprovalStep;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.NodeThresholds;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.Votes;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl.AssigneeRule;
import org.openmetadata.service.governance.workflows.inheritance.ParentChange;
import org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver.WorkflowStartVariables;

class DerivedAssigneesTest {
  private static final String ALICE = "<#E::user::alice>";
  private static final String BOB = "<#E::user::bob>";

  private static final NodeThresholds TWO_TO_APPROVE = new NodeThresholds(2, 2, null, false);

  @Test
  void aThresholdDropsToTheUsersStillAbleToVote() {
    Votes capped =
        DerivedAssignees.thresholds(
            List.of(ALICE), new NodeThresholds(3, 3, null, false), new Votes(3, 3, 0, 0), false);

    assertEquals(1, capped.approvalThreshold());
    assertEquals(1, capped.rejectionThreshold());
  }

  @Test
  void aRejectionNeverLowersTheApprovalsStillNeeded() {
    Votes afterRejection =
        DerivedAssignees.thresholds(List.of(BOB), TWO_TO_APPROVE, new Votes(2, 2, 0, 1), false);

    assertEquals(2, afterRejection.approvalThreshold());
    assertEquals(2, afterRejection.rejectionThreshold());
  }

  @Test
  void aThresholdLoweredWhenReviewersLeftComesBackWhenTheyReturn() {
    Votes lowered =
        DerivedAssignees.thresholds(List.of(ALICE), TWO_TO_APPROVE, new Votes(2, 2, 0, 0), false);
    Votes restored =
        DerivedAssignees.thresholds(List.of(ALICE, BOB), TWO_TO_APPROVE, lowered, false);

    assertEquals(1, lowered.approvalThreshold());
    assertEquals(2, restored.approvalThreshold());
    assertEquals(2, restored.rejectionThreshold());
  }

  @Test
  void aThresholdNeverExceedsTheNodes() {
    Votes capped =
        DerivedAssignees.thresholds(
            List.of(ALICE, BOB),
            new NodeThresholds(1, 1, null, false),
            new Votes(1, 1, 0, 0),
            false);

    assertEquals(1, capped.approvalThreshold());
    assertEquals(1, capped.rejectionThreshold());
  }

  @Test
  void everyAssigneeMustApproveUnderAllAssigneesMode() {
    Votes all =
        DerivedAssignees.thresholds(
            List.of(ALICE, BOB),
            new NodeThresholds(1, 1, WorkflowStartVariables.APPROVAL_MODE_ALL_ASSIGNEES, false),
            new Votes(1, 1, 1, 0),
            false);

    assertEquals(3, all.approvalThreshold());
  }

  @Test
  void anEmptyListIsNotCapped() {
    Votes empty =
        DerivedAssignees.thresholds(
            List.of(), new NodeThresholds(3, 3, null, false), new Votes(1, 1, 0, 0), false);

    assertEquals(3, empty.approvalThreshold());
    assertEquals(3, empty.rejectionThreshold());
  }

  @Test
  void aStepWhoseRequestCountsAgreementInItsCatalogClosesOnEachResolution() {
    Votes catalog =
        DerivedAssignees.thresholds(
            List.of(ALICE, BOB), new NodeThresholds(2, 2, null, true), new Votes(1, 1, 0, 0), true);

    assertEquals(1, catalog.approvalThreshold());
    assertEquals(1, catalog.rejectionThreshold());
  }

  @Test
  void aStepsTaskFollowsItsRuleOnlyWhileItHoldsThePublishedListLessTheVoters() {
    ApprovalStep step = step(Set.of(ALICE, BOB), Set.of(BOB));

    assertTrue(DerivedAssigneeRefresh.holdsWhatTheRulePublished(task("alice"), step));
    assertFalse(DerivedAssigneeRefresh.holdsWhatTheRulePublished(task("carol"), step));
    assertFalse(DerivedAssigneeRefresh.holdsWhatTheRulePublished(task("alice", "carol"), step));
  }

  @Test
  void aTaskEmptiedForAnEmptyDerivedListStillHoldsItSoItsStepIsBroughtInLine() {
    DerivedAssignees nobody =
        new DerivedAssignees(List.of(), new Votes(1, 1, 0, 0), DerivedAssignees.Outcome.REASSIGN);

    assertTrue(DerivedAssigneeRefresh.holdsDerived(task(), nobody));
    assertFalse(DerivedAssigneeRefresh.holdsDerived(task("alice"), nobody));
  }

  @Test
  void aParentChangeReachesTheRefreshJobAsItWasQueued() {
    ParentChange change =
        new ParentChange(
            "glossary",
            UUID.randomUUID(),
            "Business",
            0.3,
            Set.of("reviewers", "owners"),
            "admin",
            new ParentChange.Author(true, "ScraperBot"));
    BackgroundJob job =
        new BackgroundJob()
            .withJobArgs(JsonUtils.readValue(JsonUtils.pojoToJson(change), Object.class));

    assertEquals(change, DerivedAssigneeRefreshJob.argsOf(job));
  }

  @Test
  void aTaskARefreshWroteKeepsFollowingItsRuleAfterTheEngineFellBehind() {
    ApprovalStep step = step(Set.of(ALICE), Set.of());

    assertTrue(
        DerivedAssigneeRefresh.followsTheRule(
            task("carol").withUpdatedBy(WorkflowEventConsumer.GOVERNANCE_BOT), step));
    assertFalse(DerivedAssigneeRefresh.followsTheRule(task("carol").withUpdatedBy("admin"), step));
  }

  private static ApprovalStep step(Set<String> published, Set<String> voters) {
    return new ApprovalStep(
        "runtime-task",
        AssigneeRule.from("{}"),
        "Approve_assignees",
        published,
        Set.of(),
        true,
        List.of(),
        voters,
        new Votes(1, 1, 0, 0),
        new NodeThresholds(1, 1, null, false),
        null);
  }

  private static Task task(String... userNames) {
    return new Task()
        .withAssignees(
            Arrays.stream(userNames)
                .map(
                    name ->
                        new EntityReference()
                            .withId(UUID.randomUUID())
                            .withType("user")
                            .withFullyQualifiedName(name))
                .toList());
  }

  @Test
  void aStepWithNobodyLeftIsApprovedUnlessARejectionDecidesIt() {
    assertEquals(
        DerivedAssignees.Outcome.APPROVE_AUTOMATICALLY,
        DerivedAssignees.outcome(List.of(), EmptyAssigneeStrategy.NONE, new Votes(2, 2, 1, 0)));
    assertEquals(
        DerivedAssignees.Outcome.KEEP,
        DerivedAssignees.outcome(List.of(), EmptyAssigneeStrategy.NONE, new Votes(2, 2, 0, 1)));
  }

  @Test
  void anyOtherStepTakesTheDerivedList() {
    assertEquals(
        DerivedAssignees.Outcome.REASSIGN,
        DerivedAssignees.outcome(List.of(), EmptyAssigneeStrategy.WAIT, new Votes(1, 1, 0, 0)));
    assertEquals(
        DerivedAssignees.Outcome.REASSIGN,
        DerivedAssignees.outcome(
            List.of(ALICE), EmptyAssigneeStrategy.NONE, new Votes(1, 1, 0, 1)));
  }

  @Test
  void assigneesAreTheSameWhenTheyNameTheSameEntitiesInAnyOrder() {
    EntityReference alice = new EntityReference().withId(UUID.randomUUID()).withType("user");
    EntityReference bob = new EntityReference().withId(UUID.randomUUID()).withType("user");

    assertTrue(DerivedAssigneeRefresh.sameAssignees(List.of(alice, bob), List.of(bob, alice)));
    assertFalse(DerivedAssigneeRefresh.sameAssignees(List.of(alice), List.of(alice, bob)));
    assertTrue(DerivedAssigneeRefresh.sameAssignees(null, List.of()));
  }
}
