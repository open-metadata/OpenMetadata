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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.service.governance.approval.ApprovalDecisionService;
import org.openmetadata.service.governance.approval.ChangeRequestRun;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.ApprovalStep;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.NodeThresholds;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.Votes;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl.AssigneeRule;

/**
 * An automatic approval whose resolution failed is undone: the engine first, and only then the
 * change request's approval, so a step the resolution completed keeps the decision that published
 * its edit, and an approval nobody gave never stays on a request still under review. The engine
 * and the decision store are the boundaries, so they are the only collaborators replaced.
 */
class DerivedAssigneeRefreshUndoTest {
  private static final UUID REQUEST = UUID.randomUUID();
  private static final int REVISION = 2;

  private MockedStatic<ApprovalStepRuntime> engine;
  private MockedStatic<ApprovalDecisionService> decisions;

  @BeforeEach
  void setUp() {
    engine = mockStatic(ApprovalStepRuntime.class);
    decisions = mockStatic(ApprovalDecisionService.class);
  }

  @AfterEach
  void tearDown() {
    engine.close();
    decisions.close();
  }

  @Test
  void aRequestsApprovalIsWithdrawnOnceTheEngineStepIsCancelled() {
    RuntimeException failure = new RuntimeException("resolve failed");

    DerivedAssigneeRefresh.undoAutomaticApproval(
        step(new ChangeRequestRun(REQUEST, REVISION, "wf")), failure);

    engine.verify(() -> ApprovalStepRuntime.cancelAutomaticApproval(any()));
    decisions.verify(() -> ApprovalDecisionService.withdrawAutomaticApproval(REQUEST, REVISION));
    assertArrayEquals(new Throwable[0], failure.getSuppressed());
  }

  @Test
  void aStepTheEngineCouldNotCancelKeepsTheRequestsApprovalAndReportsTheResolutionsFailure() {
    RuntimeException failure = new RuntimeException("resolve failed");
    RuntimeException engineDown = new RuntimeException("engine down");
    engine.when(() -> ApprovalStepRuntime.cancelAutomaticApproval(any())).thenThrow(engineDown);

    assertDoesNotThrow(
        () ->
            DerivedAssigneeRefresh.undoAutomaticApproval(
                step(new ChangeRequestRun(REQUEST, REVISION, "wf")), failure));

    decisions.verify(
        () -> ApprovalDecisionService.withdrawAutomaticApproval(any(), anyInt()), never());
    assertArrayEquals(new Throwable[] {engineDown}, failure.getSuppressed());
  }

  @Test
  void aWithdrawalThatFailsIsAttachedToTheResolutionsFailureInsteadOfReplacingIt() {
    RuntimeException failure = new RuntimeException("resolve failed");
    RuntimeException storeDown = new RuntimeException("store down");
    decisions
        .when(() -> ApprovalDecisionService.withdrawAutomaticApproval(REQUEST, REVISION))
        .thenThrow(storeDown);

    assertDoesNotThrow(
        () ->
            DerivedAssigneeRefresh.undoAutomaticApproval(
                step(new ChangeRequestRun(REQUEST, REVISION, "wf")), failure));

    assertArrayEquals(new Throwable[] {storeDown}, failure.getSuppressed());
  }

  @Test
  void aStepReviewingNoRequestOnlyCancelsTheEngineStep() {
    DerivedAssigneeRefresh.undoAutomaticApproval(
        step(null), new RuntimeException("resolve failed"));

    engine.verify(() -> ApprovalStepRuntime.cancelAutomaticApproval(any()));
    decisions.verify(
        () -> ApprovalDecisionService.withdrawAutomaticApproval(any(), anyInt()), never());
  }

  private static ApprovalStep step(ChangeRequestRun request) {
    return new ApprovalStep(
        "runtime-task",
        AssigneeRule.from("{}"),
        "Approve_assignees",
        Set.of(),
        Set.of(),
        true,
        List.of(),
        Set.of(),
        new Votes(1, 1, 0, 0),
        new NodeThresholds(1, 1, null, false),
        request);
  }
}
