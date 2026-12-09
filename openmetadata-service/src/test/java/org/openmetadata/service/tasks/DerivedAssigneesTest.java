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
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.ApprovalStep;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.Votes;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl.AssigneeRule;

class DerivedAssigneesTest {
  private static final String ALICE = "<#E::user::alice>";
  private static final String BOB = "<#E::user::bob>";

  @Test
  void aThresholdDropsToTheUsersStillAbleToReachIt() {
    Votes capped = DerivedAssignees.cappedThresholds(List.of(ALICE), new Votes(3, 2, 1, 0));

    assertEquals(2, capped.approvalThreshold());
    assertEquals(1, capped.rejectionThreshold());
  }

  @Test
  void aThresholdIsNeverRaised() {
    Votes capped = DerivedAssignees.cappedThresholds(List.of(ALICE, BOB), new Votes(1, 1, 0, 0));

    assertEquals(1, capped.approvalThreshold());
    assertEquals(1, capped.rejectionThreshold());
  }

  @Test
  void anEmptyListIsNotCapped() {
    Votes empty = DerivedAssignees.cappedThresholds(List.of(), new Votes(3, 3, 0, 0));

    assertEquals(3, empty.approvalThreshold());
    assertEquals(3, empty.rejectionThreshold());
  }

  @Test
  void aStepWithoutThresholdsKeepsNone() {
    Votes capped = DerivedAssignees.cappedThresholds(List.of(ALICE), new Votes(null, null, 0, 0));

    assertEquals(null, capped.approvalThreshold());
    assertEquals(null, capped.rejectionThreshold());
  }

  @Test
  void aStepsTaskFollowsItsRuleOnlyWhileItHoldsThePublishedListLessTheVoters() {
    ApprovalStep step = step(Set.of(ALICE, BOB), Set.of(BOB));

    assertTrue(DerivedAssigneeRefresh.holdsWhatTheRulePublished(task("alice"), step));
    assertFalse(DerivedAssigneeRefresh.holdsWhatTheRulePublished(task("carol"), step));
    assertFalse(DerivedAssigneeRefresh.holdsWhatTheRulePublished(task("alice", "carol"), step));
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
        DerivedAssignees.outcome(
            List.of(), EmptyAssigneeStrategy.NONE, new Votes(2, 2, 1, 0), true));
    assertEquals(
        DerivedAssignees.Outcome.KEEP,
        DerivedAssignees.outcome(
            List.of(), EmptyAssigneeStrategy.NONE, new Votes(2, 2, 0, 1), true));
  }

  @Test
  void anyOtherStepTakesTheDerivedList() {
    assertEquals(
        DerivedAssignees.Outcome.REASSIGN,
        DerivedAssignees.outcome(
            List.of(), EmptyAssigneeStrategy.WAIT, new Votes(1, 1, 0, 0), true));
    assertEquals(
        DerivedAssignees.Outcome.REASSIGN,
        DerivedAssignees.outcome(
            List.of(), EmptyAssigneeStrategy.NONE, new Votes(1, 1, 0, 0), false));
    assertEquals(
        DerivedAssignees.Outcome.REASSIGN,
        DerivedAssignees.outcome(
            List.of(ALICE), EmptyAssigneeStrategy.NONE, new Votes(1, 1, 0, 1), true));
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
