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

package org.openmetadata.service.governance.workflows.elements.nodes.userTask;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.governance.workflows.Workflow.SUPERSEDED_BY_NEWER_RUN;
import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.GOVERNANCE_BOT;

import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.task.service.delegate.DelegateTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.changeRequest.ReviewPolicy;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.LifecycleMove;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.DataAccessRequestPayload;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolution;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle.ReviewedRange;
import org.openmetadata.service.governance.workflows.util.ChangePreviewUtils;
import org.openmetadata.service.governance.workflows.util.ChangePreviewUtils.CyclePreview;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.tasks.TaskLocks;
import org.openmetadata.service.tasks.TaskResolutionScope;
import org.openmetadata.service.util.AsyncService;

class CreateTaskTest {

  @Test
  void approvalThresholdKeepsTheNodeValueWithoutTheAllAssigneesMode() {
    assertEquals(1, CreateTask.resolveApprovalThreshold(null, 1, users(3)));
    assertEquals(2, CreateTask.resolveApprovalThreshold(null, 2, users(3)));
    assertEquals(1, CreateTask.resolveApprovalThreshold("anyAssignee", 1, users(3)));
  }

  @Test
  void allAssigneesModeRaisesTheThresholdToTheEntryCount() {
    assertEquals(3, CreateTask.resolveApprovalThreshold("allAssignees", 1, users(3)));
    assertEquals(1, CreateTask.resolveApprovalThreshold("allAssignees", 1, List.of(team())));
    assertEquals(2, CreateTask.resolveApprovalThreshold("allAssignees", 2, List.of(team())));
    assertEquals(1, CreateTask.resolveApprovalThreshold("allAssignees", 1, null));
  }

  @Test
  void approvalThresholdNeverExceedsTheUsersAbleToVote() {
    assertEquals(1, CreateTask.resolveApprovalThreshold(null, 2, users(1)));
    assertEquals(1, CreateTask.resolveApprovalThreshold("allAssignees", 2, users(1)));
    assertEquals(2, CreateTask.resolveApprovalThreshold(null, 3, users(2)));
    assertEquals(2, CreateTask.resolveApprovalThreshold(null, 2, List.of(users(1).get(0), team())));
    assertEquals(2, CreateTask.resolveApprovalThreshold(null, 2, List.of()));
  }

  @Test
  void rejectionThresholdNeverExceedsTheUsersAbleToVote() {
    assertEquals(1, CreateTask.capAtUsersAbleToVote(2, users(1)));
    assertEquals(2, CreateTask.capAtUsersAbleToVote(2, users(2)));
    assertEquals(2, CreateTask.capAtUsersAbleToVote(2, List.of(users(1).get(0), team())));
    assertEquals(2, CreateTask.capAtUsersAbleToVote(2, List.of()));
    assertEquals(1, CreateTask.reviewPolicy(2, 2, true, users(1)).getRejectionThreshold());
  }

  @Test
  void changeRequestPolicyNeverRequiresMoreApprovalsThanTheUsersAbleToVote() {
    ReviewPolicy oneReviewerLeft = CreateTask.reviewPolicy(2, 1, true, users(1));
    assertEquals(1, oneReviewerLeft.getApprovalThreshold());
    assertEquals(1, oneReviewerLeft.getRejectionThreshold());
    assertTrue(oneReviewerLeft.getPartialDecisions());

    assertEquals(2, CreateTask.reviewPolicy(2, 1, true, users(3)).getApprovalThreshold());
    assertEquals(
        2,
        CreateTask.reviewPolicy(2, 1, false, List.of(users(1).get(0), team()))
            .getApprovalThreshold());
  }

  private static List<EntityReference> users(int count) {
    return java.util.stream.IntStream.range(0, count)
        .mapToObj(
            index ->
                new EntityReference()
                    .withId(UUID.randomUUID())
                    .withType("user")
                    .withName("reviewer" + index))
        .toList();
  }

  private static EntityReference team() {
    return new EntityReference().withId(UUID.randomUUID()).withType("team").withName("reviewers");
  }

  @Test
  void testResolveExistingTaskAssigneesDefersToCurrentDatabaseAssignmentsDuringPendingStart() {
    EntityReference existingAssignee =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("user")
            .withName("shared_user2")
            .withFullyQualifiedName("shared_user2");
    EntityReference workflowAssignee =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("user")
            .withName("shared_user1")
            .withFullyQualifiedName("shared_user1");

    Task existingTask =
        new Task()
            .withId(UUID.randomUUID())
            .withWorkflowStageId(TaskRepository.PENDING_WORKFLOW_START_STAGE_ID)
            .withAssignees(List.of(existingAssignee));

    List<EntityReference> resolved =
        CreateTask.resolveExistingTaskAssignees(
            existingTask, List.of(workflowAssignee), List.of(workflowAssignee), "review");

    assertNull(resolved);
  }

  @Test
  void testResolveExistingTaskAssigneesPreservesDatabaseAssignmentsAfterMaterialization() {
    EntityReference existingAssignee =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("user")
            .withName("shared_user2")
            .withFullyQualifiedName("shared_user2");
    EntityReference workflowAssignee =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("user")
            .withName("shared_user1")
            .withFullyQualifiedName("shared_user1");

    Task existingTask =
        new Task()
            .withId(UUID.randomUUID())
            .withWorkflowStageId("review")
            .withAssignees(List.of(existingAssignee));

    List<EntityReference> resolved =
        CreateTask.resolveExistingTaskAssignees(
            existingTask, List.of(workflowAssignee), List.of(workflowAssignee), "review");

    assertNull(resolved);
  }

  @Test
  void testResolveExistingTaskAssigneesUsesWorkflowAssigneesForWorkflowNativeTasks() {
    EntityReference workflowAssignee =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("user")
            .withName("shared_user1")
            .withFullyQualifiedName("shared_user1");

    Task existingTask =
        new Task().withId(UUID.randomUUID()).withWorkflowStageId("review").withAssignees(null);

    List<EntityReference> resolved =
        CreateTask.resolveExistingTaskAssignees(
            existingTask, List.of(workflowAssignee), null, "review");

    assertEquals(List.of(workflowAssignee), resolved);
  }

  @ParameterizedTest
  @CsvSource({"assigned,new", "assigned,ack", "ack,new"})
  void returningIncidentClearsAssigneesInTheStageUpdate(String currentStage, String targetStage) {
    Task existingTask =
        new Task()
            .withType(TaskEntityType.TestCaseResolution)
            .withWorkflowStageId(currentStage)
            .withAssignees(users(1));

    assertEquals(
        List.of(),
        CreateTask.resolveExistingTaskAssignees(existingTask, List.of(), List.of(), targetStage));
  }

  @ParameterizedTest
  @CsvSource({"new,ack", "new,assigned", "ack,resolved", "assigned,resolved", "new,new"})
  void staleEmptyAssigneesDoNotClearLaterAssignments(String currentStage, String targetStage) {
    List<EntityReference> assignees = users(1);
    Task existingTask =
        new Task()
            .withType(TaskEntityType.TestCaseResolution)
            .withWorkflowStageId(currentStage)
            .withAssignees(assignees);
    assertEquals(
        assignees,
        CreateTask.resolveExistingTaskAssignees(existingTask, List.of(), List.of(), targetStage));
  }

  @Test
  void testShouldSkipDeletedWorkflowManagedDraftTaskWhenPendingDraftWasRemoved() {
    assertTrue(CreateTask.shouldSkipDeletedWorkflowManagedDraftTask(UUID.randomUUID(), true, null));
  }

  @Test
  void testShouldNotSkipTaskMaterializationForWorkflowNativeOrExistingTasks() {
    Task existingTask = new Task().withId(UUID.randomUUID());

    assertFalse(
        CreateTask.shouldSkipDeletedWorkflowManagedDraftTask(UUID.randomUUID(), false, null));
    assertFalse(CreateTask.shouldSkipDeletedWorkflowManagedDraftTask(null, true, null));
    assertFalse(
        CreateTask.shouldSkipDeletedWorkflowManagedDraftTask(
            UUID.randomUUID(), true, existingTask));
  }

  @Test
  void testFindExistingTaskWithRetryBridgesTransientDraftVisibilityGap() {
    UUID taskId = UUID.randomUUID();
    TaskRepository taskRepository = Mockito.mock(TaskRepository.class);
    Task existingTask = new Task().withId(taskId);

    when(taskRepository.find(taskId, Include.ALL))
        .thenThrow(EntityNotFoundException.byId(taskId.toString()))
        .thenReturn(existingTask);

    Task resolvedTask = CreateTask.findExistingTaskWithRetry(taskRepository, taskId, true);

    assertEquals(existingTask, resolvedTask);
    verify(taskRepository, times(2)).find(taskId, Include.ALL);
  }

  @Test
  void testFindExistingTaskWithRetryDoesSingleLookupForNonWorkflowManagedTasks() {
    UUID taskId = UUID.randomUUID();
    TaskRepository taskRepository = Mockito.mock(TaskRepository.class);
    Task existingTask = new Task().withId(taskId);

    when(taskRepository.find(taskId, Include.ALL)).thenReturn(existingTask);

    Task resolvedTask = CreateTask.findExistingTaskWithRetry(taskRepository, taskId, false);

    assertEquals(existingTask, resolvedTask);
    verify(taskRepository).find(taskId, Include.ALL);
  }

  @Test
  void testFindExistingTaskWithRetryReturnsNullAfterExhaustingWorkflowManagedLookup() {
    UUID taskId = UUID.randomUUID();
    TaskRepository taskRepository = Mockito.mock(TaskRepository.class);

    when(taskRepository.find(taskId, Include.ALL))
        .thenThrow(EntityNotFoundException.byId(taskId.toString()));

    Task resolvedTask = CreateTask.findExistingTaskWithRetry(taskRepository, taskId, true);

    assertNull(resolvedTask);
    verify(taskRepository, times(6)).find(taskId, Include.ALL);
  }

  @Test
  void testIsTerminalTaskStatusReturnsTrueForResolvedStates() {
    assertTrue(CreateTask.isTerminalTaskStatus(TaskEntityStatus.Rejected));
    assertTrue(CreateTask.isTerminalTaskStatus(TaskEntityStatus.Completed));
    assertTrue(CreateTask.isTerminalTaskStatus(TaskEntityStatus.Cancelled));
    assertTrue(CreateTask.isTerminalTaskStatus(TaskEntityStatus.Failed));
    assertTrue(CreateTask.isTerminalTaskStatus(TaskEntityStatus.Revoked));
    assertTrue(CreateTask.isTerminalTaskStatus(TaskEntityStatus.Expired));
  }

  @Test
  void testIsTerminalTaskStatusReturnsFalseForOpenStates() {
    assertFalse(CreateTask.isTerminalTaskStatus(TaskEntityStatus.Open));
    assertFalse(CreateTask.isTerminalTaskStatus(TaskEntityStatus.InProgress));
    assertFalse(CreateTask.isTerminalTaskStatus(TaskEntityStatus.Pending));
    // ManualRevoke is a live substate — access is still granted at the source and the workflow
    // is parked waiting for a human to confirm the revoke — so it must classify as non-terminal.
    assertFalse(CreateTask.isTerminalTaskStatus(TaskEntityStatus.ManualRevoke));
    // Approved and Granted are non-terminal so the next-stage CreateTask listener
    // (e.g. Data Access Request's ApprovedAccess → GrantedAccess advancement) can
    // update status/workflowStageId/availableTransitions instead of preserving
    // stale state. See the DataAccessRequestTaskWorkflow.json edges.
    assertFalse(CreateTask.isTerminalTaskStatus(TaskEntityStatus.Approved));
    assertFalse(CreateTask.isTerminalTaskStatus(TaskEntityStatus.Granted));
    assertFalse(CreateTask.isTerminalTaskStatus(null));
  }

  @Test
  void testTaskRepositoryActiveStatusesMatchTerminalPredicate() {
    List<TaskEntityStatus> expected =
        java.util.Arrays.stream(TaskEntityStatus.values())
            .filter(s -> !CreateTask.isTerminalTaskStatus(s))
            .toList();
    assertEquals(
        expected,
        TaskRepository.NON_TERMINAL_TASK_STATUSES,
        () ->
            "TaskRepository.NON_TERMINAL_TASK_STATUSES drifted from CreateTask.isTerminalTaskStatus. "
                + "Add the new non-terminal status to NON_TERMINAL_TASK_STATUSES so the duplicate-DAR "
                + "guard keeps treating it as active.");
  }

  // ---- resolveEffectiveDueDate ----

  @Test
  void testResolveEffectiveDueDatePreservesRequestedDueDateForNonGrantedStatus() {
    Long requested = 999L;
    assertEquals(
        requested,
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Approved,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "P14D"),
            requested));
    assertEquals(
        requested,
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Open,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "P14D"),
            requested));
  }

  @Test
  void testResolveEffectiveDueDatePreservesRequestedDueDateWhenPayloadIsNull() {
    Long requested = 999L;
    assertEquals(
        requested,
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, null, requested));
  }

  @Test
  void testResolveEffectiveDueDatePreservesRequestedDueDateWhenPayloadIsLiteralNullString() {
    // Flowable can hand back the literal JSON string "null", which deserializes to a null POJO.
    // readDataAccessRequestPayload must yield an empty payload, not NPE on getDuration().
    Long requested = 999L;
    assertEquals(
        requested,
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, "null", requested));
  }

  @Test
  void testResolveEffectiveExpirationDateReturnsNullForLiteralNullStringPayload() {
    assertNull(
        CreateTask.resolveEffectiveExpirationDate(
            TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, "null"));
  }

  @Test
  void testResolveEffectiveDueDatePreservesRequestedDueDateForNonDarTaskPayload() {
    Long requested = 999L;
    assertEquals(
        requested,
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted, TaskEntityType.GlossaryApproval, "plain-string", requested));
  }

  @Test
  void testResolveEffectiveDueDateThrowsForInvalidDarPayload() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CreateTask.resolveEffectiveDueDate(
                TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, "plain-string", 999L));
  }

  @Test
  void testResolveEffectiveDueDatePreservesRequestedDueDateWhenDurationKeyAbsent() {
    Long requested = 999L;
    assertEquals(
        requested,
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            Map.of("accessType", "FullAccess"),
            requested));
  }

  @Test
  void testResolveEffectiveDueDatePreservesRequestedDueDateWhenDurationIsNonString() {
    Long requested = 999L;
    assertEquals(
        requested,
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", 14),
            requested));
  }

  @Test
  void testResolveEffectiveDueDatePreservesRequestedDueDateWhenDurationIsBlank() {
    Long requested = 999L;
    assertEquals(
        requested,
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "   "),
            requested));
  }

  @Test
  void testResolveEffectiveDueDateComputesDayDuration() {
    long before = System.currentTimeMillis();
    Long result =
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "P14D"),
            0L);
    long after = System.currentTimeMillis();

    long fourteenDays = 14L * 24 * 60 * 60 * 1000;
    assertTrue(result >= before + fourteenDays);
    assertTrue(result <= after + fourteenDays);
  }

  @Test
  void testResolveEffectiveDueDateParsesJsonStringPayload() {
    long before = System.currentTimeMillis();
    Long result =
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            "{\"accessType\":\"FullAccess\",\"duration\":\"P14D\",\"reason\":\"audit\"}",
            0L);
    long after = System.currentTimeMillis();

    long fourteenDays = 14L * 24 * 60 * 60 * 1000;
    assertTrue(result >= before + fourteenDays);
    assertTrue(result <= after + fourteenDays);
  }

  @Test
  void testResolveEffectiveDueDateComputesHourDuration() {
    long before = System.currentTimeMillis();
    Long result =
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "PT2H"),
            0L);
    long after = System.currentTimeMillis();

    long twoHours = 2L * 60 * 60 * 1000;
    assertTrue(result >= before + twoHours);
    assertTrue(result <= after + twoHours);
  }

  @Test
  void testResolveEffectiveDueDateComputesMonthDuration() {
    long before = System.currentTimeMillis();
    Long result =
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "P1M"),
            0L);
    long after = System.currentTimeMillis();

    long expectedMin =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(before), ZoneOffset.UTC)
            .plus(Period.ofMonths(1))
            .toInstant()
            .toEpochMilli();
    long expectedMax =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(after), ZoneOffset.UTC)
            .plus(Period.ofMonths(1))
            .toInstant()
            .toEpochMilli();
    assertTrue(result >= expectedMin && result <= expectedMax);
  }

  @Test
  void testResolveEffectiveDueDateComputesYearDuration() {
    long before = System.currentTimeMillis();
    Long result =
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "P1Y"),
            0L);
    long after = System.currentTimeMillis();

    long expectedMin =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(before), ZoneOffset.UTC)
            .plus(Period.ofYears(1))
            .toInstant()
            .toEpochMilli();
    long expectedMax =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(after), ZoneOffset.UTC)
            .plus(Period.ofYears(1))
            .toInstant()
            .toEpochMilli();
    assertTrue(result >= expectedMin && result <= expectedMax);
  }

  @Test
  void testResolveEffectiveDueDateComputesCombinedPeriod() {
    long before = System.currentTimeMillis();
    Long result =
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "P2Y3M"),
            0L);
    long after = System.currentTimeMillis();

    long expectedMin =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(before), ZoneOffset.UTC)
            .plus(Period.of(2, 3, 0))
            .toInstant()
            .toEpochMilli();
    long expectedMax =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(after), ZoneOffset.UTC)
            .plus(Period.of(2, 3, 0))
            .toInstant()
            .toEpochMilli();
    assertTrue(result >= expectedMin && result <= expectedMax);
  }

  @Test
  void testResolveEffectiveDueDateFallsBackForUnparseableDuration() {
    Long requested = 999L;
    assertEquals(
        requested,
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "not-a-duration"),
            requested));
  }

  // ---- resolveEffectiveExpirationDate ----

  @Test
  void testResolveEffectiveExpirationDateReturnsNullForNonGrantedStatus() {
    assertNull(
        CreateTask.resolveEffectiveExpirationDate(
            TaskEntityStatus.Approved,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "P14D")));
    assertNull(
        CreateTask.resolveEffectiveExpirationDate(
            TaskEntityStatus.Open, TaskEntityType.DataAccessRequest, Map.of("duration", "P14D")));
    assertNull(
        CreateTask.resolveEffectiveExpirationDate(
            TaskEntityStatus.Revoked,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "P14D")));
  }

  @Test
  void testResolveEffectiveExpirationDateReturnsNullForNullPayload() {
    assertNull(
        CreateTask.resolveEffectiveExpirationDate(
            TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, null));
  }

  @Test
  void testResolveEffectiveExpirationDateReturnsNullForNonDarTaskPayload() {
    assertNull(
        CreateTask.resolveEffectiveExpirationDate(
            TaskEntityStatus.Granted, TaskEntityType.GlossaryApproval, "plain"));
  }

  @Test
  void testResolveEffectiveExpirationDateThrowsForInvalidDarPayload() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CreateTask.resolveEffectiveExpirationDate(
                TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, "plain"));
  }

  @Test
  void testResolveEffectiveExpirationDateReturnsNullWhenDurationMissingOrBlank() {
    assertNull(
        CreateTask.resolveEffectiveExpirationDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            Map.of("accessType", "FullAccess")));
    assertNull(
        CreateTask.resolveEffectiveExpirationDate(
            TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, Map.of("duration", "  ")));
  }

  @Test
  void testResolveEffectiveExpirationDateReturnsNullForNonStringDuration() {
    assertNull(
        CreateTask.resolveEffectiveExpirationDate(
            TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, Map.of("duration", 14)));
  }

  @Test
  void testResolveEffectiveExpirationDateReturnsNullForUnparseableDuration() {
    assertNull(
        CreateTask.resolveEffectiveExpirationDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "not-a-duration")));
  }

  @Test
  void testResolveEffectiveExpirationDateComputesDayDuration() {
    long before = System.currentTimeMillis();
    Long result =
        CreateTask.resolveEffectiveExpirationDate(
            TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, Map.of("duration", "P14D"));
    long after = System.currentTimeMillis();

    assertNotNull(result);
    long fourteenDays = 14L * 24 * 60 * 60 * 1000;
    assertTrue(result >= before + fourteenDays);
    assertTrue(result <= after + fourteenDays);
  }

  @Test
  void testResolveEffectiveExpirationDateComputesHourDuration() {
    long before = System.currentTimeMillis();
    Long result =
        CreateTask.resolveEffectiveExpirationDate(
            TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, Map.of("duration", "PT2H"));
    long after = System.currentTimeMillis();

    assertNotNull(result);
    long twoHours = 2L * 60 * 60 * 1000;
    assertTrue(result >= before + twoHours);
    assertTrue(result <= after + twoHours);
  }

  @Test
  void testResolveEffectiveExpirationDateIsIdempotentWhenPayloadAlreadyHasIt() {
    // Re-entry into the Granted stage (or upstream-set value) must not overwrite the
    // existing expirationDate — that would silently extend access on every reload.
    Long existing = 1700000000000L;
    Long result =
        CreateTask.resolveEffectiveExpirationDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "P14D", "expirationDate", existing));
    assertEquals(existing, result);
  }

  // ---- withGrantExpirationDate ----

  @Test
  void testWithGrantExpirationDateMergesIntoPayloadOnGranted() {
    Map<String, Object> payload =
        Map.of("accessType", "Masked", "duration", "P14D", "reason", "audit");
    Object result =
        CreateTask.withGrantExpirationDate(
            TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, payload);

    assertTrue(result instanceof DataAccessRequestPayload);
    DataAccessRequestPayload mergedPayload = (DataAccessRequestPayload) result;
    assertEquals("Masked", mergedPayload.getAccessType().value());
    assertEquals("P14D", mergedPayload.getDuration());
    assertEquals("audit", mergedPayload.getReason());
    Object expiration = mergedPayload.getExpirationDate();
    assertNotNull(expiration);
    assertTrue(expiration instanceof Long);
    long expirationMillis = (Long) expiration;
    assertTrue(expirationMillis > System.currentTimeMillis());
  }

  @Test
  void testWithGrantExpirationDateParsesJsonStringPayload() {
    Object result =
        CreateTask.withGrantExpirationDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            "{\"accessType\":\"FullAccess\",\"duration\":\"P14D\",\"reason\":\"audit\"}");

    assertTrue(result instanceof DataAccessRequestPayload);
    DataAccessRequestPayload mergedPayload = (DataAccessRequestPayload) result;
    assertEquals("FullAccess", mergedPayload.getAccessType().value());
    assertEquals("P14D", mergedPayload.getDuration());
    assertNotNull(mergedPayload.getExpirationDate());
  }

  @Test
  void testWithGrantExpirationDateReturnsSameRefWhenNotGranted() {
    Map<String, Object> payload = Map.of("duration", "P14D");
    assertSame(
        payload,
        CreateTask.withGrantExpirationDate(
            TaskEntityStatus.Approved, TaskEntityType.DataAccessRequest, payload));
  }

  @Test
  void testWithGrantExpirationDateReturnsSameRefWhenNoDuration() {
    Map<String, Object> payload = Map.of("accessType", "FullAccess");
    assertSame(
        payload,
        CreateTask.withGrantExpirationDate(
            TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, payload));
  }

  @Test
  void testWithGrantExpirationDateReturnsSameRefWhenPayloadAlreadyHasExpirationDate() {
    Map<String, Object> payload = Map.of("duration", "P14D", "expirationDate", 1700000000000L);
    assertSame(
        payload,
        CreateTask.withGrantExpirationDate(
            TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, payload));
  }

  @Test
  void testWithGrantExpirationDateReturnsSameRefForNonDarTaskPayload() {
    assertSame(
        "string",
        CreateTask.withGrantExpirationDate(
            TaskEntityStatus.Granted, TaskEntityType.GlossaryApproval, "string"));
    assertNull(
        CreateTask.withGrantExpirationDate(
            TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, null));
  }

  @Test
  void testWithGrantExpirationDateThrowsForInvalidDarPayload() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CreateTask.withGrantExpirationDate(
                TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, "string"));
  }

  @Test
  void testWithGrantExpirationDateDoesNotMutateOriginalPayload() {
    // The payload comes in from the workflow runtime; mutating it could leak state into
    // subsequent listeners. Confirm we produce a fresh map and leave the input alone.
    Map<String, Object> payload = Map.of("duration", "P14D");
    Object result =
        CreateTask.withGrantExpirationDate(
            TaskEntityStatus.Granted, TaskEntityType.DataAccessRequest, payload);

    assertFalse(payload.containsKey("expirationDate"));
    assertTrue(result instanceof DataAccessRequestPayload);
    assertNotNull(((DataAccessRequestPayload) result).getExpirationDate());
  }

  @Test
  void testResolveEffectiveDueDateWithNullRequestedDueDateAndValidDurationReturnsComputedValue() {
    Long result =
        CreateTask.resolveEffectiveDueDate(
            TaskEntityStatus.Granted,
            TaskEntityType.DataAccessRequest,
            Map.of("duration", "P14D"),
            null);
    assertNotNull(result);
    assertTrue(result > System.currentTimeMillis());
  }

  @Test
  void testExtractPayloadCreatedByIgnoresNonRecognizerTaskPayload() {
    assertNull(CreateTask.extractPayloadCreatedBy("plain", TaskEntityType.GlossaryApproval));
  }

  @Test
  void testExtractPayloadCreatedByThrowsForInvalidRecognizerPayload() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CreateTask.extractPayloadCreatedBy("plain", TaskEntityType.RecognizerFeedbackApproval));
  }

  // ---- parseMillisFromIso8601Duration ----

  @Test
  void testParseMillisFromIso8601DurationHandlesDays() {
    long before = System.currentTimeMillis();
    Long result = CreateTask.parseMillisFromIso8601Duration("P7D", 0L);
    long after = System.currentTimeMillis();

    long sevenDays = 7L * 24 * 60 * 60 * 1000;
    assertTrue(result >= before + sevenDays && result <= after + sevenDays);
  }

  @Test
  void testParseMillisFromIso8601DurationHandlesHoursAndMinutes() {
    long before = System.currentTimeMillis();
    Long result = CreateTask.parseMillisFromIso8601Duration("PT1H30M", 0L);
    long after = System.currentTimeMillis();

    long ninetyMin = 90L * 60 * 1000;
    assertTrue(result >= before + ninetyMin && result <= after + ninetyMin);
  }

  @Test
  void testParseMillisFromIso8601DurationHandlesMonths() {
    long before = System.currentTimeMillis();
    Long result = CreateTask.parseMillisFromIso8601Duration("P3M", 0L);
    long after = System.currentTimeMillis();

    long expectedMin =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(before), ZoneOffset.UTC)
            .plus(Period.ofMonths(3))
            .toInstant()
            .toEpochMilli();
    long expectedMax =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(after), ZoneOffset.UTC)
            .plus(Period.ofMonths(3))
            .toInstant()
            .toEpochMilli();
    assertTrue(result >= expectedMin && result <= expectedMax);
  }

  @Test
  void testParseMillisFromIso8601DurationHandlesYearsAndMonths() {
    long before = System.currentTimeMillis();
    Long result = CreateTask.parseMillisFromIso8601Duration("P1Y6M", 0L);
    long after = System.currentTimeMillis();

    long expectedMin =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(before), ZoneOffset.UTC)
            .plus(Period.of(1, 6, 0))
            .toInstant()
            .toEpochMilli();
    long expectedMax =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(after), ZoneOffset.UTC)
            .plus(Period.of(1, 6, 0))
            .toInstant()
            .toEpochMilli();
    assertTrue(result >= expectedMin && result <= expectedMax);
  }

  @Test
  void testParseMillisFromIso8601DurationReturnsFallbackForInvalidInput() {
    Long fallback = 12345L;
    assertEquals(fallback, CreateTask.parseMillisFromIso8601Duration("not-a-duration", fallback));
    assertEquals(fallback, CreateTask.parseMillisFromIso8601Duration("", fallback));
  }

  @Test
  void testParseMillisFromIso8601DurationReturnsFallbackForNullFallback() {
    assertNull(CreateTask.parseMillisFromIso8601Duration("garbage", null));
  }

  @Test
  void priorApprovalPayloadBelongsToTheExactAsset() {
    final var repository = Mockito.mock(TaskRepository.class);
    final UUID workflow = UUID.randomUUID();
    final var target =
        new EntityReference()
            .withType(Entity.PROMPT_TEMPLATE)
            .withId(UUID.randomUUID())
            .withFullyQualifiedName("shared");
    final var replaced =
        new EntityReference().withType(Entity.PROMPT_TEMPLATE).withId(UUID.randomUUID());
    final var differentType =
        new EntityReference().withType(Entity.AI_SKILL).withId(target.getId());
    when(repository.listNonTerminalTasksByEntityAndCategory("shared", TaskCategory.Approval))
        .thenReturn(
            List.of(
                approvalWithPayload(differentType, workflow, "other type"),
                approvalWithPayload(replaced, workflow, "replaced asset"),
                approvalWithPayload(target, workflow, "current asset")));

    List<Task> priors =
        CreateTask.findPriorOpenApprovals(repository, target, workflow, UUID.randomUUID(), null);
    assertEquals(List.of("current asset"), priors.stream().map(Task::getPayload).toList());
  }

  private static Task approvalWithPayload(EntityReference about, UUID workflow, String payload) {
    return new Task()
        .withAbout(about)
        .withWorkflowDefinitionId(workflow)
        .withWorkflowInstanceId(UUID.randomUUID())
        .withStatus(TaskEntityStatus.Open)
        .withPayload(payload);
  }

  // ---- decidesSameMove / withCurrentStage ----

  @Test
  void aLifecycleApprovalReplacesOnlyAnEarlierApprovalOfTheSameMove() {
    LifecycleMove onboarding =
        new LifecycleMove()
            .withStage(EntityStatus.IN_REVIEW)
            .withTargetStage(EntityStatus.APPROVED);
    LifecycleMove deprecate =
        new LifecycleMove()
            .withStage(EntityStatus.IN_REVIEW)
            .withTargetStage(EntityStatus.DEPRECATED);
    Task priorOnboarding =
        new Task().withPayload(Map.of(CreateTask.LIFECYCLE_MOVE_KEY, onboarding));

    assertTrue(CreateTask.decidesSameMove(priorOnboarding, onboarding));
    assertFalse(CreateTask.decidesSameMove(priorOnboarding, deprecate));
  }

  @Test
  void anApprovalAskedFromAnEarlierStageIsReplacedByTheSameMoveFromTheStageNow() {
    LifecycleMove fromDraft =
        new LifecycleMove().withStage(EntityStatus.DRAFT).withTargetStage(EntityStatus.DEPRECATED);
    LifecycleMove fromReview =
        new LifecycleMove()
            .withStage(EntityStatus.IN_REVIEW)
            .withTargetStage(EntityStatus.DEPRECATED);
    Task priorFromDraft = new Task().withPayload(Map.of(CreateTask.LIFECYCLE_MOVE_KEY, fromDraft));

    assertTrue(CreateTask.decidesSameMove(priorFromDraft, fromReview));
  }

  @Test
  void anEarlierApprovalThatGatesNoMoveIsStillReplaced() {
    LifecycleMove deprecate =
        new LifecycleMove()
            .withStage(EntityStatus.IN_REVIEW)
            .withTargetStage(EntityStatus.DEPRECATED);

    assertTrue(CreateTask.decidesSameMove(new Task().withPayload(Map.of()), deprecate));
    assertTrue(CreateTask.decidesSameMove(new Task(), deprecate));
  }

  @Test
  void anApprovalThatGatesNoMoveReplacesAnyEarlierOneAsBefore() {
    assertTrue(CreateTask.decidesSameMove(new Task().withPayload(Map.of()), null));
  }

  @Test
  void aMoveFromAnyStageNamesTheStageTheAssetIsIn() {
    LifecycleMove fromAnyStage = new LifecycleMove().withTargetStage(EntityStatus.DEPRECATED);
    Domain domain = new Domain().withEntityStatus(EntityStatus.APPROVED);

    LifecycleMove resolved = CreateTask.withCurrentStage(fromAnyStage, domain);

    assertEquals(EntityStatus.APPROVED, resolved.getStage());
    assertEquals(EntityStatus.DEPRECATED, resolved.getTargetStage());
    LifecycleMove fixed =
        new LifecycleMove().withStage(EntityStatus.DRAFT).withTargetStage(EntityStatus.IN_REVIEW);
    assertSame(fixed, CreateTask.withCurrentStage(fixed, domain));
  }

  // ---- isSupersedablePriorApprovalTask ----

  @Test
  void testIsSupersedableWhenPriorBelongsToEarlierRunOfSameWorkflow() {
    UUID workflowDefinitionId = UUID.randomUUID();
    Task prior =
        new Task()
            .withId(UUID.randomUUID())
            .withStatus(TaskEntityStatus.Open)
            .withWorkflowDefinitionId(workflowDefinitionId)
            .withWorkflowInstanceId(UUID.randomUUID());

    assertTrue(
        CreateTask.isSupersedablePriorApprovalTask(
            prior, workflowDefinitionId, UUID.randomUUID(), null));
  }

  @Test
  void testIsNotSupersedableWhenNoPriorTaskExists() {
    assertFalse(
        CreateTask.isSupersedablePriorApprovalTask(
            null, UUID.randomUUID(), UUID.randomUUID(), null));
  }

  @Test
  void testIsNotSupersedableWhenPriorHasNoWorkflowInstance() {
    UUID workflowDefinitionId = UUID.randomUUID();
    Task prior =
        new Task().withId(UUID.randomUUID()).withWorkflowDefinitionId(workflowDefinitionId);

    assertFalse(
        CreateTask.isSupersedablePriorApprovalTask(
            prior, workflowDefinitionId, UUID.randomUUID(), null));
  }

  @Test
  void testIsNotSupersedableWhenPriorIsTheSameRun() {
    UUID workflowDefinitionId = UUID.randomUUID();
    UUID workflowInstanceId = UUID.randomUUID();
    Task prior =
        new Task()
            .withId(UUID.randomUUID())
            .withWorkflowDefinitionId(workflowDefinitionId)
            .withWorkflowInstanceId(workflowInstanceId);

    assertFalse(
        CreateTask.isSupersedablePriorApprovalTask(
            prior, workflowDefinitionId, workflowInstanceId, null));
  }

  @Test
  void testIsNotSupersedableAcrossDifferentWorkflowDefinitions() {
    Task prior =
        new Task()
            .withId(UUID.randomUUID())
            .withWorkflowDefinitionId(UUID.randomUUID())
            .withWorkflowInstanceId(UUID.randomUUID());

    assertFalse(
        CreateTask.isSupersedablePriorApprovalTask(
            prior, UUID.randomUUID(), UUID.randomUUID(), null));
  }

  @Test
  void testIsNotSupersedableWhenCurrentWorkflowDefinitionUnknown() {
    Task prior =
        new Task()
            .withId(UUID.randomUUID())
            .withWorkflowDefinitionId(UUID.randomUUID())
            .withWorkflowInstanceId(UUID.randomUUID());

    assertFalse(CreateTask.isSupersedablePriorApprovalTask(prior, null, UUID.randomUUID(), null));
  }

  @Test
  void testIsNotSupersedableWhenCurrentWorkflowInstanceUnknown() {
    UUID workflowDefinitionId = UUID.randomUUID();
    Task prior =
        new Task()
            .withId(UUID.randomUUID())
            .withWorkflowDefinitionId(workflowDefinitionId)
            .withWorkflowInstanceId(UUID.randomUUID());

    assertFalse(
        CreateTask.isSupersedablePriorApprovalTask(prior, workflowDefinitionId, null, null));
  }

  @Test
  void testIsSupersedableWhenPriorMissingDefinitionIdButInstanceResolvesIt() {
    // Tasks migrated from the pre-2.0 thread model carry a workflowInstanceId but no
    // workflowDefinitionId. The fallback resolves the definition id from the instance so the
    // supersede match still fires instead of comparing against null and leaving a duplicate.
    UUID workflowDefinitionId = UUID.randomUUID();
    UUID priorInstanceId = UUID.randomUUID();
    Task prior = new Task().withId(UUID.randomUUID()).withWorkflowInstanceId(priorInstanceId);
    WorkflowInstanceRepository workflowInstanceRepository =
        Mockito.mock(WorkflowInstanceRepository.class);
    when(workflowInstanceRepository.getById(priorInstanceId))
        .thenReturn(new WorkflowInstance().withWorkflowDefinitionId(workflowDefinitionId));

    try (MockedStatic<Entity> entityMock = Mockito.mockStatic(Entity.class)) {
      entityMock
          .when(() -> Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE))
          .thenReturn(workflowInstanceRepository);

      assertTrue(
          CreateTask.isSupersedablePriorApprovalTask(
              prior, workflowDefinitionId, UUID.randomUUID(), null));
    }
  }

  @Test
  void testIsNotSupersedableWhenPriorDefinitionIdUnresolvable() {
    // No workflowDefinitionId on the task and the instance record is gone (getById -> null): the
    // fallback yields null, so the task is left alone rather than wrongly superseded.
    UUID priorInstanceId = UUID.randomUUID();
    Task prior = new Task().withId(UUID.randomUUID()).withWorkflowInstanceId(priorInstanceId);
    WorkflowInstanceRepository workflowInstanceRepository =
        Mockito.mock(WorkflowInstanceRepository.class);
    when(workflowInstanceRepository.getById(priorInstanceId)).thenReturn(null);

    try (MockedStatic<Entity> entityMock = Mockito.mockStatic(Entity.class)) {
      entityMock
          .when(() -> Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE))
          .thenReturn(workflowInstanceRepository);

      assertFalse(
          CreateTask.isSupersedablePriorApprovalTask(
              prior, UUID.randomUUID(), UUID.randomUUID(), null));
    }
  }

  @Test
  void testIsNotSupersedableWhenPriorTaskIsTerminal() {
    UUID workflowDefinitionId = UUID.randomUUID();
    Task prior =
        new Task()
            .withId(UUID.randomUUID())
            .withWorkflowDefinitionId(workflowDefinitionId)
            .withWorkflowInstanceId(UUID.randomUUID())
            .withStatus(TaskEntityStatus.Cancelled);

    assertFalse(
        CreateTask.isSupersedablePriorApprovalTask(
            prior, workflowDefinitionId, UUID.randomUUID(), null));
  }

  @Test
  void testIsSupersedableWhenPriorTaskIsApprovedButNotYetTerminal() {
    UUID workflowDefinitionId = UUID.randomUUID();
    Task prior =
        new Task()
            .withId(UUID.randomUUID())
            .withWorkflowDefinitionId(workflowDefinitionId)
            .withWorkflowInstanceId(UUID.randomUUID())
            .withStatus(TaskEntityStatus.Approved);

    assertTrue(
        CreateTask.isSupersedablePriorApprovalTask(
            prior, workflowDefinitionId, UUID.randomUUID(), null));
  }

  @Test
  void aTaskCanReplaceTheSameChangeRequestOrAnUnscopedEvent() {
    final UUID workflowDefinitionId = UUID.randomUUID();
    final UUID requestId = UUID.randomUUID();
    final UUID replacementRunId = UUID.randomUUID();
    final Task prior =
        new Task()
            .withId(UUID.randomUUID())
            .withWorkflowDefinitionId(workflowDefinitionId)
            .withWorkflowInstanceId(UUID.randomUUID())
            .withPayload(Map.of(ChangePreviewUtils.CHANGE_REQUEST_ID_KEY, requestId.toString()));

    assertTrue(
        CreateTask.isSupersedablePriorApprovalTask(
            prior, workflowDefinitionId, replacementRunId, requestId));
    assertFalse(
        CreateTask.isSupersedablePriorApprovalTask(
            prior, workflowDefinitionId, replacementRunId, UUID.randomUUID()));
    assertTrue(
        CreateTask.isSupersedablePriorApprovalTask(
            prior, workflowDefinitionId, replacementRunId, null));
  }

  @Test
  void aChangeRequestSelectsItsOwnPriorReviewAndLeavesDefaultApprovalsOpen() {
    final UUID workflowDefinitionId = UUID.randomUUID();
    final UUID requestId = UUID.randomUUID();
    final Task defaultApproval =
        openApproval(workflowDefinitionId, 1_000L).withUpdatedBy("first-writer");
    final Task priorReview =
        openApproval(workflowDefinitionId, 2_000L)
            .withUpdatedBy("second-writer")
            .withPayload(Map.of(ChangePreviewUtils.CHANGE_REQUEST_ID_KEY, requestId.toString()));
    final TaskRepository tasks = Mockito.mock(TaskRepository.class);
    when(tasks.listNonTerminalTasksByEntityAndCategory(
            REVIEW_TARGET.getFullyQualifiedName(), TaskCategory.Approval))
        .thenReturn(List.of(defaultApproval, priorReview));

    final List<Task> replacements =
        CreateTask.findPriorOpenApprovals(
            tasks, REVIEW_TARGET, workflowDefinitionId, UUID.randomUUID(), requestId);

    assertEquals(List.of(priorReview.getId()), replacements.stream().map(Task::getId).toList());
  }

  // ---- reviewsStaleRevision ----

  @Test
  void testRunOfAReplacedRevisionReviewsAStaleRevision() {
    // Revision 2's run created its task first; revision 1's run finishes last and must not
    // supersede it.
    DelegateTask delegateTask = changeRequestRun();
    try (MockedStatic<ChangeRequestService> requests = mockStatic(ChangeRequestService.class)) {
      requests.when(() -> ChangeRequestService.isActiveRevision(any(), eq(1))).thenReturn(false);

      assertTrue(CreateTask.reviewsStaleRevision(delegateTask));
    }
  }

  @Test
  void testRunOfTheActiveRevisionIsNotStale() {
    DelegateTask delegateTask = changeRequestRun();
    try (MockedStatic<ChangeRequestService> requests = mockStatic(ChangeRequestService.class)) {
      requests.when(() -> ChangeRequestService.isActiveRevision(any(), eq(1))).thenReturn(true);

      assertFalse(CreateTask.reviewsStaleRevision(delegateTask));
    }
  }

  @Test
  void testRunOfAReplacedRevisionLeavesTheLiveReviewAlone() {
    TaskRepository taskRepository = Mockito.mock(TaskRepository.class);
    try (MockedStatic<ChangeRequestService> requests = mockStatic(ChangeRequestService.class)) {
      requests.when(() -> ChangeRequestService.isActiveRevision(any(), eq(1))).thenReturn(false);

      supersedeFor(changeRequestRun(), taskRepository);
    }

    verify(taskRepository, never()).listNonTerminalTasksByEntityAndCategory(any(), any());
  }

  @Test
  void testRunOfTheActiveRevisionSupersedesTheRequestersPriorReview() {
    TaskRepository taskRepository = Mockito.mock(TaskRepository.class);
    try (MockedStatic<ChangeRequestService> requests = mockStatic(ChangeRequestService.class)) {
      requests.when(() -> ChangeRequestService.isActiveRevision(any(), eq(1))).thenReturn(true);

      supersedeFor(changeRequestRun(), taskRepository);
    }

    verify(taskRepository)
        .listNonTerminalTasksByEntityAndCategory("glossary", TaskCategory.Approval);
  }

  @Test
  void aPriorApprovalAReviewerDecidedSinceItWasListedKeepsItsRun() {
    UUID workflowDefinitionId = UUID.randomUUID();
    Task prior = openApprovalOf(workflowDefinitionId);
    TaskRepository taskRepository = Mockito.mock(TaskRepository.class);
    when(taskRepository.listNonTerminalTasksByEntityAndCategory("glossary", TaskCategory.Approval))
        .thenReturn(List.of(prior));
    when(taskRepository.closeIfStillOpen(prior.getId(), "karan", SUPERSEDED_BY_NEWER_RUN))
        .thenReturn(false);

    try (MockedStatic<AsyncService> async = mockStatic(AsyncService.class)) {
      supersede(taskRepository, workflowDefinitionId);

      async.verify(AsyncService::getInstance, never());
    }
  }

  @Test
  void aPriorApprovalStillOpenIsClosedAndItsRunEnded() {
    UUID workflowDefinitionId = UUID.randomUUID();
    Task prior = openApprovalOf(workflowDefinitionId);
    TaskRepository taskRepository = Mockito.mock(TaskRepository.class);
    when(taskRepository.listNonTerminalTasksByEntityAndCategory("glossary", TaskCategory.Approval))
        .thenReturn(List.of(prior));
    when(taskRepository.closeIfStillOpen(prior.getId(), "karan", SUPERSEDED_BY_NEWER_RUN))
        .thenReturn(true);
    AsyncService asyncService = Mockito.mock(AsyncService.class);
    when(asyncService.submitDatabaseTask(
            any(), eq(prior.getWorkflowInstanceId().toString()), any()))
        .thenReturn(CompletableFuture.completedFuture(null));

    try (MockedStatic<AsyncService> async = mockStatic(AsyncService.class)) {
      async.when(AsyncService::getInstance).thenReturn(asyncService);

      supersede(taskRepository, workflowDefinitionId);

      verify(asyncService)
          .submitDatabaseTask(any(), eq(prior.getWorkflowInstanceId().toString()), any());
    }
  }

  @Test
  void aSupersededRunWithAnotherBranchStillOpenIsEndedHoldingThatBranchsTask() throws Exception {
    Task sibling = openApprovalOf(UUID.randomUUID());
    List<UUID> locked = new CopyOnWriteArrayList<>();
    TaskResolutionScope.useTaskLocks(
        (taskId, wait) -> {
          locked.add(taskId);
          return Optional.of(() -> {});
        });
    try {
      SupersededRun run = runSupersededRunTermination(PROCESS_DELETED, List.of(sibling));

      verify(run.workflows()).terminateWorkflowInstance(any(), any(), eq(SUPERSEDED_BY_NEWER_RUN));
      verify(run.tasks())
          .closeIfStillOpen(sibling.getId(), GOVERNANCE_BOT, SUPERSEDED_BY_NEWER_RUN);
      assertTrue(locked.contains(sibling.getId()), locked.toString());
    } finally {
      TaskResolutionScope.useTaskLocks(TaskLocks.THIS_SERVER_ONLY);
    }
  }

  @Test
  void aSupersededRunWhoseOtherBranchAnotherServerStillResolvesKeepsItsProcess() throws Exception {
    Task sibling = openApprovalOf(UUID.randomUUID());
    TaskResolutionScope.useTaskLocks(
        (taskId, wait) ->
            taskId.equals(sibling.getId()) ? Optional.empty() : Optional.of(() -> {}));
    try {
      SupersededRun run = runSupersededRunTermination(PROCESS_DELETED, List.of(sibling));

      verify(run.workflows(), never()).terminateWorkflowInstance(any(), any(), any());
    } finally {
      TaskResolutionScope.useTaskLocks(TaskLocks.THIS_SERVER_ONLY);
    }
  }

  @Test
  void aSupersededRunWithNoOtherOpenTaskIsEnded() throws Exception {
    SupersededRun run = runSupersededRunTermination(PROCESS_DELETED, List.of());

    verify(run.workflows()).terminateWorkflowInstance(any(), any(), eq(SUPERSEDED_BY_NEWER_RUN));
  }

  @Test
  void aTaskTheOtherBranchOpensWhileTheSupersedeWaitsIsHeldAndClosedWithTheRun() throws Exception {
    Task resolvedMeanwhile = openApprovalOf(UUID.randomUUID());
    Task openedMeanwhile = openApprovalOf(UUID.randomUUID());
    List<UUID> locked = new CopyOnWriteArrayList<>();
    TaskResolutionScope.useTaskLocks(
        (taskId, wait) -> {
          locked.add(taskId);
          return Optional.of(() -> {});
        });
    try {
      SupersededRun run =
          runSupersededRunTermination(
              PROCESS_DELETED, List.of(resolvedMeanwhile), List.of(openedMeanwhile));

      verify(run.workflows()).terminateWorkflowInstance(any(), any(), eq(SUPERSEDED_BY_NEWER_RUN));
      verify(run.tasks())
          .closeIfStillOpen(openedMeanwhile.getId(), GOVERNANCE_BOT, SUPERSEDED_BY_NEWER_RUN);
      assertTrue(locked.contains(openedMeanwhile.getId()), locked.toString());
    } finally {
      TaskResolutionScope.useTaskLocks(TaskLocks.THIS_SERVER_ONLY);
    }
  }

  @Test
  void aSupersededRunWhoseProcessDeleteFailsKeepsItsOtherBranchsTaskOpen() throws Exception {
    Task sibling = openApprovalOf(UUID.randomUUID());

    SupersededRun run = runSupersededRunTermination(!PROCESS_DELETED, List.of(sibling));

    verify(run.workflows()).terminateWorkflowInstance(any(), any(), eq(SUPERSEDED_BY_NEWER_RUN));
    verify(run.tasks(), never())
        .closeIfStillOpen(sibling.getId(), GOVERNANCE_BOT, SUPERSEDED_BY_NEWER_RUN);
  }

  private static final boolean PROCESS_DELETED = true;

  private record SupersededRun(WorkflowHandler workflows, TaskRepository tasks) {}

  // Supersedes an open prior, then runs the async termination the supersede dispatches, with the
  // prior Cancelled, its run still holding otherOpenTasks and its process delete ending as given.
  @SafeVarargs
  private static SupersededRun runSupersededRunTermination(
      boolean isProcessDeleted, List<Task> otherOpenTasks, List<Task>... laterReads)
      throws Exception {
    UUID workflowDefinitionId = UUID.randomUUID();
    Task prior = openApprovalOf(workflowDefinitionId);
    Task cancelled = openApprovalOf(workflowDefinitionId).withId(prior.getId());
    cancelled.setWorkflowInstanceId(prior.getWorkflowInstanceId());
    cancelled.setStatus(TaskEntityStatus.Cancelled);
    TaskRepository taskRepository = Mockito.mock(TaskRepository.class);
    when(taskRepository.listNonTerminalTasksByEntityAndCategory("glossary", TaskCategory.Approval))
        .thenReturn(List.of(prior));
    when(taskRepository.closeIfStillOpen(prior.getId(), "karan", SUPERSEDED_BY_NEWER_RUN))
        .thenReturn(true);
    when(taskRepository.findCommittedTask(prior.getId())).thenReturn(cancelled);
    when(taskRepository.hydrateStoredTask(cancelled)).thenReturn(cancelled);
    when(taskRepository.listOtherOpenTasksOfRun(cancelled)).thenReturn(otherOpenTasks, laterReads);
    AsyncService asyncService = Mockito.mock(AsyncService.class);
    List<Callable<?>> dispatched = new ArrayList<>();
    when(asyncService.submitDatabaseTask(any(), anyString(), any()))
        .thenAnswer(
            invocation -> {
              dispatched.add(invocation.getArgument(2));
              return CompletableFuture.completedFuture(null);
            });
    WorkflowHandler workflows = Mockito.mock(WorkflowHandler.class);
    when(workflows.terminateWorkflowInstance(any(), any(), any())).thenReturn(isProcessDeleted);
    try (MockedStatic<AsyncService> async = mockStatic(AsyncService.class);
        MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<WorkflowHandler> handler = mockStatic(WorkflowHandler.class)) {
      async.when(AsyncService::getInstance).thenReturn(asyncService);
      entity.when(() -> Entity.getEntityRepository(Entity.TASK)).thenReturn(taskRepository);
      handler.when(WorkflowHandler::getInstance).thenReturn(workflows);

      supersede(taskRepository, workflowDefinitionId);
      for (Callable<?> termination : dispatched) {
        termination.call();
      }
    }
    assertEquals(1, dispatched.size());
    return new SupersededRun(workflows, taskRepository);
  }

  @Test
  void aRunContinuingInsideAResolutionSupersedesAPriorBeingResolvedOnceThatResolutionEnds()
      throws Exception {
    UUID workflowDefinitionId = UUID.randomUUID();
    Task prior = openApprovalOf(workflowDefinitionId);
    TaskRepository taskRepository = Mockito.mock(TaskRepository.class);
    when(taskRepository.listNonTerminalTasksByEntityAndCategory("glossary", TaskCategory.Approval))
        .thenReturn(List.of(prior));
    CountDownLatch priorHeld = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CompletableFuture<Void> anotherReviewer =
        CompletableFuture.runAsync(
            () -> {
              try (TaskResolutionScope ignored = TaskResolutionScope.open(prior.getId())) {
                priorHeld.countDown();
                awaitQuietly(release);
              }
            });
    assertTrue(priorHeld.await(5, TimeUnit.SECONDS));

    try (TaskResolutionScope ignored = TaskResolutionScope.open(UUID.randomUUID())) {
      assertTimeout(Duration.ofSeconds(5), () -> supersede(taskRepository, workflowDefinitionId));
      verify(taskRepository, never()).closeIfStillOpen(any(), any(), any());
    } finally {
      release.countDown();
    }

    anotherReviewer.get(5, TimeUnit.SECONDS);
    verify(taskRepository).closeIfStillOpen(eq(prior.getId()), any(), any());
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static final EntityReference REVIEW_TARGET =
      new EntityReference()
          .withType(Entity.GLOSSARY)
          .withId(UUID.randomUUID())
          .withFullyQualifiedName("glossary");

  private static Task openApprovalOf(UUID workflowDefinitionId) {
    return new Task()
        .withId(UUID.randomUUID())
        .withAbout(REVIEW_TARGET)
        .withStatus(TaskEntityStatus.Open)
        .withWorkflowDefinitionId(workflowDefinitionId)
        .withWorkflowInstanceId(UUID.randomUUID());
  }

  private static void supersede(TaskRepository taskRepository, UUID workflowDefinitionId) {
    DelegateTask delegateTask = Mockito.mock(DelegateTask.class);
    when(delegateTask.getProcessDefinitionId()).thenReturn("GlossaryTermApprovalWorkflow:1:1");
    new CreateTask()
        .supersedePriorApprovalTask(
            delegateTask,
            taskRepository,
            openApprovalOf(workflowDefinitionId)
                .withCategory(TaskCategory.Approval)
                .withUpdatedBy("karan"));
  }

  private static void supersedeFor(DelegateTask delegateTask, TaskRepository taskRepository) {
    new CreateTask()
        .supersedePriorApprovalTask(
            delegateTask,
            taskRepository,
            new Task()
                .withAbout(
                    new EntityReference()
                        .withType(Entity.GLOSSARY)
                        .withId(UUID.randomUUID())
                        .withFullyQualifiedName("glossary"))
                .withCategory(TaskCategory.Approval)
                .withWorkflowDefinitionId(UUID.randomUUID())
                .withWorkflowInstanceId(UUID.randomUUID())
                .withUpdatedBy("karan"));
  }

  @Test
  void testRunWithoutAChangeRequestIsNeverStale() {
    assertFalse(CreateTask.reviewsStaleRevision(Mockito.mock(DelegateTask.class)));
  }

  // ---- resolveRequester ----

  @Test
  void testResolveRequesterUsesGlobalEditorForChangeRequestRun() {
    DelegateTask delegateTask = changeRequestRun();
    when(delegateTask.getVariable("global_updatedBy")).thenReturn("karan");
    // The gate leaves the held edit unpublished, so the persisted entity carries the previous
    // editor.
    Glossary entity = new Glossary().withUpdatedBy("admin");

    String requester = new CreateTask().resolveRequester(delegateTask, entity, null);

    assertEquals(
        "karan",
        requester,
        "A change request's task must key to the editor who caused this run, not the entity");
  }

  @Test
  void testResolveRequesterFallsBackToEntityForOtherRuns() {
    DelegateTask delegateTask = Mockito.mock(DelegateTask.class);
    Glossary entity = new Glossary().withUpdatedBy("admin");

    String requester = new CreateTask().resolveRequester(delegateTask, entity, null);

    assertEquals("admin", requester, "Other tasks keep the entity-derived requester");
  }

  @Test
  void testResolveRequesterFallsBackWhenGlobalEditorBlank() {
    DelegateTask delegateTask = changeRequestRun();
    when(delegateTask.getVariable("global_updatedBy")).thenReturn(null);
    Glossary entity = new Glossary().withUpdatedBy("admin");

    String requester = new CreateTask().resolveRequester(delegateTask, entity, null);

    assertEquals(
        "admin", requester, "A missing global editor must fall back, never null the requester");
  }

  // A run that reviews a change request carries the request in its global variables.
  private static DelegateTask changeRequestRun() {
    DelegateTask delegateTask = Mockito.mock(DelegateTask.class);
    when(delegateTask.getVariable("global_changeRequestId"))
        .thenReturn(UUID.randomUUID().toString());
    when(delegateTask.getVariable("global_changeRequestRevision")).thenReturn(1);
    when(delegateTask.getVariable("global_changeRequestWorkflow")).thenReturn("HookWorkflow");
    return delegateTask;
  }

  // ---- resolveUserReferenceOrDefault (createdBy alignment) ----

  @Test
  void testResolveUserReferenceOrDefaultResolvesRequesterByName() {
    EntityReference fallback =
        new EntityReference().withType("user").withName("admin").withFullyQualifiedName("admin");
    EntityReference karan =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("user")
            .withName("karan")
            .withFullyQualifiedName("karan");

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity
          .when(() -> Entity.getEntityReferenceByName(Entity.USER, "karan", Include.NON_DELETED))
          .thenReturn(karan);

      EntityReference ref = new CreateTask().resolveUserReferenceOrDefault("karan", fallback);

      assertEquals(
          "karan", ref.getName(), "createdBy must resolve to the requester, not the fallback");
    }
  }

  @Test
  void testResolveUserReferenceOrDefaultFallsBackWhenLookupFails() {
    EntityReference fallback =
        new EntityReference().withType("user").withName("admin").withFullyQualifiedName("admin");

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity
          .when(() -> Entity.getEntityReferenceByName(Entity.USER, "ghost", Include.NON_DELETED))
          .thenThrow(new RuntimeException("not found"));

      EntityReference ref = new CreateTask().resolveUserReferenceOrDefault("ghost", fallback);

      assertEquals("admin", ref.getName(), "An unresolvable user must keep the fallback creator");
    }
  }

  @Test
  void testIsNotSupersedableWhenPriorTaskHasApprovedResolution() {
    UUID workflowDefinitionId = UUID.randomUUID();
    Task prior =
        new Task()
            .withId(UUID.randomUUID())
            .withWorkflowDefinitionId(workflowDefinitionId)
            .withWorkflowInstanceId(UUID.randomUUID())
            .withStatus(TaskEntityStatus.Approved)
            .withResolution(new TaskResolution().withType(TaskResolutionType.Approved));

    assertFalse(
        CreateTask.isSupersedablePriorApprovalTask(
            prior, workflowDefinitionId, UUID.randomUUID(), null));
  }

  // The new task continues the oldest open approval's cycle, whatever order the store lists them
  // in.
  @Test
  void testPriorOpenApprovalsAreListedOldestFirst() {
    UUID workflowDefinitionId = UUID.randomUUID();
    EntityReference about =
        new EntityReference()
            .withType(Entity.GLOSSARY)
            .withId(UUID.randomUUID())
            .withFullyQualifiedName("glossary");
    Task newer = openApproval(workflowDefinitionId, 2_000L).withAbout(about);
    Task older = openApproval(workflowDefinitionId, 1_000L).withAbout(about);
    TaskRepository taskRepository = Mockito.mock(TaskRepository.class);
    when(taskRepository.listNonTerminalTasksByEntityAndCategory("glossary", TaskCategory.Approval))
        .thenReturn(List.of(newer, older));

    List<Task> priors =
        CreateTask.findPriorOpenApprovals(
            taskRepository, about, workflowDefinitionId, UUID.randomUUID(), null);

    assertEquals(List.of(older.getId(), newer.getId()), priors.stream().map(Task::getId).toList());
  }

  @Test
  void testAnApprovalWithNoCarriedPreviewMarksAFailedReadIncomplete() {
    Map<String, Object> payload = Map.of("feedback", "keep me");

    Object result =
        CreateTask.approvalPayload(
            TaskEntityType.GlossaryApproval,
            new GlossaryTerm().withName("term").withFullyQualifiedName("glossary.term"),
            payload,
            null,
            () ->
                new CreateTask.PreviewChanges(
                    null,
                    () -> {
                      throw EntityNotFoundException.byMessage("glossaryTerm was deleted");
                    }));

    assertEquals(
        Map.of("feedback", "keep me", ChangePreviewUtils.PROPOSED_CHANGES_INCOMPLETE_KEY, true),
        result);
  }

  @Test
  void testUnreadablePriorApprovalRangeKeepsTheCarriedPreviewIncomplete() {
    UUID termId = UUID.randomUUID();
    GlossaryTerm term =
        new GlossaryTerm().withId(termId).withFullyQualifiedName("glossary.term").withVersion(0.3);
    Task prior = openApproval(UUID.randomUUID(), 1_000L);
    Map<String, Object> payload =
        Map.of(
            ChangePreviewUtils.PROPOSED_CHANGES_KEY,
            Map.of("description", new ChangePreviewUtils.FieldDiff(List.of("Proposed"), List.of())),
            ChangePreviewUtils.PROPOSED_CHANGES_BASE_VERSION_KEY,
            0.1);
    Map<String, Object> expected = new HashMap<>(payload);
    expected.put(ChangePreviewUtils.PROPOSED_CHANGES_INCOMPLETE_KEY, true);

    Map<String, Object> store = new HashMap<>();
    DelegateExecution execution = Mockito.mock(DelegateExecution.class);
    when(execution.getCurrentActivityId()).thenReturn("review.task");
    when(execution.getVariable(Mockito.anyString()))
        .thenAnswer(invocation -> store.get(invocation.getArgument(0)));
    Mockito.doAnswer(invocation -> store.put(invocation.getArgument(0), invocation.getArgument(1)))
        .when(execution)
        .setVariable(Mockito.anyString(), Mockito.any());
    WorkflowVariableHandler variables = new WorkflowVariableHandler(execution);
    ApprovalCycle.recordReviewedRange(variables, new ReviewedRange(termId, 0.1, 0.2, 100L));

    EntityRepository<?> repository = Mockito.mock(EntityRepository.class);
    Mockito.doReturn(term).when(repository).find(termId, Include.ALL, false);
    Mockito.doReturn(term).when(repository).getVersion(termId, "0.3");
    WorkflowHandler workflowHandler = Mockito.mock(WorkflowHandler.class);
    when(workflowHandler.priorApprovalStart(prior.getId(), term))
        .thenThrow(new FlowableException("Prior task completed before its range could be read"));

    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<WorkflowHandler> workflows = mockStatic(WorkflowHandler.class)) {
      entity.when(() -> Entity.getEntityTypeFromObject(term)).thenReturn(Entity.GLOSSARY_TERM);
      entity.when(() -> Entity.getEntityRepository(Entity.GLOSSARY_TERM)).thenReturn(repository);
      workflows.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);

      Object result =
          CreateTask.approvalPayload(
              TaskEntityType.GlossaryApproval,
              term,
              payload,
              null,
              () ->
                  new CreateTask.PreviewChanges(
                      null,
                      () ->
                          CreateTask.cyclePreview(
                              variables,
                              "GlossaryTermApprovalWorkflow",
                              term,
                              List.of(prior),
                              false)));

      assertEquals(expected, result);
    }

    assertTrue(ApprovalCycle.reviewedRange(variables, "review", termId).isEmpty());
    assertNull(store.get("review_" + ApprovalCycle.REVIEWED_RANGE_VARIABLE));
    assertNull(store.get("global_" + ApprovalCycle.REVIEWED_RANGE_VARIABLE));
  }

  @Test
  void testFailedHistoryReadClearsReviewedRangeInsteadOfLeavingPlaceholder() {
    UUID termId = UUID.randomUUID();
    GlossaryTerm term =
        new GlossaryTerm().withId(termId).withName("term").withFullyQualifiedName("glossary.term");
    Map<String, Object> store = new HashMap<>();
    DelegateExecution execution = Mockito.mock(DelegateExecution.class);
    when(execution.getCurrentActivityId()).thenReturn("review.task");
    when(execution.getVariable(Mockito.anyString()))
        .thenAnswer(inv -> store.get(inv.getArgument(0)));
    Mockito.doAnswer(inv -> store.put(inv.getArgument(0), inv.getArgument(1)))
        .when(execution)
        .setVariable(Mockito.anyString(), Mockito.any());
    WorkflowVariableHandler variables = new WorkflowVariableHandler(execution);
    ApprovalCycle.recordReviewedRange(variables, new ReviewedRange(termId, 0.1, 0.2, 100L));
    EntityRepository<?> repository = Mockito.mock(EntityRepository.class);
    when(repository.find(termId, Include.ALL, false))
        .thenThrow(EntityNotFoundException.byMessage("glossaryTerm was deleted"));

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityTypeFromObject(term)).thenReturn(Entity.GLOSSARY_TERM);
      entity.when(() -> Entity.getEntityRepository(Entity.GLOSSARY_TERM)).thenReturn(repository);

      assertThrows(
          EntityNotFoundException.class,
          () ->
              CreateTask.cyclePreview(
                  variables, "GlossaryTermApprovalWorkflow", term, List.of(), true));
    }

    assertTrue(ApprovalCycle.reviewedRange(variables, "review", termId).isEmpty());
    assertNull(store.get("review_" + ApprovalCycle.REVIEWED_RANGE_VARIABLE));
    assertNull(store.get("global_" + ApprovalCycle.REVIEWED_RANGE_VARIABLE));
  }

  // A prior task opened on a server that recorded neither its reviewed range nor its triggering
  // edit (1.13) may hold an edit this cycle cannot see, so the preview is marked incomplete.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void testPriorWithAnUnknownStartMarksThePreviewIncomplete(boolean priorStartKnown) {
    UUID termId = UUID.randomUUID();
    ChangeDescription edit =
        new ChangeDescription()
            .withPreviousVersion(0.2)
            .withFieldsUpdated(
                List.of(
                    new FieldChange()
                        .withName("description")
                        .withOldValue("D0")
                        .withNewValue("D1")));
    GlossaryTerm term =
        new GlossaryTerm()
            .withId(termId)
            .withName("term")
            .withFullyQualifiedName("glossary.term")
            .withVersion(0.3)
            .withUpdatedBy("alice")
            .withChangeDescription(edit);
    GlossaryTerm before =
        new GlossaryTerm()
            .withId(termId)
            .withName("term")
            .withFullyQualifiedName("glossary.term")
            .withVersion(0.2)
            .withUpdatedBy("alice");
    Task prior = openApproval(UUID.randomUUID(), 1_000L);
    Map<String, Object> store = new HashMap<>();
    DelegateExecution execution = Mockito.mock(DelegateExecution.class);
    when(execution.getCurrentActivityId()).thenReturn("review.task");
    when(execution.getVariable(Mockito.anyString()))
        .thenAnswer(invocation -> store.get(invocation.getArgument(0)));
    Mockito.doAnswer(invocation -> store.put(invocation.getArgument(0), invocation.getArgument(1)))
        .when(execution)
        .setVariable(Mockito.anyString(), Mockito.any());
    EntityRepository<?> repository = Mockito.mock(EntityRepository.class);
    Mockito.doReturn(term).when(repository).find(termId, Include.ALL, false);
    Mockito.doReturn(term).when(repository).getVersion(termId, "0.3");
    Mockito.doReturn(before).when(repository).getVersion(termId, "0.2");
    WorkflowHandler workflowHandler = Mockito.mock(WorkflowHandler.class);
    when(workflowHandler.priorApprovalStart(prior.getId(), term))
        .thenReturn(
            priorStartKnown
                ? new ApprovalCycle.PriorStart(OptionalDouble.of(0.2), true)
                : ApprovalCycle.PriorStart.UNKNOWN);

    CyclePreview preview;
    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<WorkflowHandler> workflows = mockStatic(WorkflowHandler.class);
        MockedStatic<WorkflowEventConsumer> events = mockStatic(WorkflowEventConsumer.class)) {
      entity.when(() -> Entity.getEntityTypeFromObject(term)).thenReturn(Entity.GLOSSARY_TERM);
      entity.when(() -> Entity.getEntityRepository(Entity.GLOSSARY_TERM)).thenReturn(repository);
      workflows.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);

      preview =
          CreateTask.cyclePreview(
              new WorkflowVariableHandler(execution),
              "GlossaryTermApprovalWorkflow",
              term,
              List.of(prior),
              false);
    }

    assertEquals(0.2, preview.baseVersion());
    assertEquals(List.of(edit), preview.changes());
    assertEquals(priorStartKnown, preview.complete());
  }

  private static Task openApproval(UUID workflowDefinitionId, long createdAt) {
    return new Task()
        .withId(UUID.randomUUID())
        .withAbout(REVIEW_TARGET)
        .withStatus(TaskEntityStatus.Open)
        .withWorkflowDefinitionId(workflowDefinitionId)
        .withWorkflowInstanceId(UUID.randomUUID())
        .withCreatedAt(createdAt);
  }

  // ---- mergeManualGrantReason ----

  @Test
  void testMergeManualGrantReasonAttachesReasonToJsonStringPayload() {
    // Flowable serializes task variables as raw JSON Strings; strict convertValue would throw
    // here — the tolerant reader must parse the String and return a typed payload.
    Object result =
        CreateTask.mergeManualGrantReason(
            "{\"accessType\":\"FullAccess\",\"duration\":\"P14D\"}", "policy override");

    assertTrue(result instanceof DataAccessRequestPayload);
    DataAccessRequestPayload dar = (DataAccessRequestPayload) result;
    assertEquals("policy override", dar.getManualGrantReason());
    assertEquals("FullAccess", dar.getAccessType().value());
    assertEquals("P14D", dar.getDuration());
  }

  @Test
  void testMergeManualGrantReasonAttachesReasonToMapPayload() {
    Object result =
        CreateTask.mergeManualGrantReason(
            Map.of("accessType", "Masked", "duration", "P7D"), "auditor request");

    assertTrue(result instanceof DataAccessRequestPayload);
    DataAccessRequestPayload dar = (DataAccessRequestPayload) result;
    assertEquals("auditor request", dar.getManualGrantReason());
    assertEquals("Masked", dar.getAccessType().value());
  }

  @Test
  void testMergeManualGrantReasonReturnsSameRefWhenReasonBlank() {
    Map<String, Object> payload = Map.of("duration", "P14D");
    assertSame(payload, CreateTask.mergeManualGrantReason(payload, null));
    assertSame(payload, CreateTask.mergeManualGrantReason(payload, ""));
    assertSame(payload, CreateTask.mergeManualGrantReason(payload, "   "));
  }

  @Test
  void testMergeManualGrantReasonBuildsFreshPayloadWhenInputNull() {
    Object result = CreateTask.mergeManualGrantReason(null, "policy override");

    assertTrue(result instanceof DataAccessRequestPayload);
    assertEquals("policy override", ((DataAccessRequestPayload) result).getManualGrantReason());
  }
}
