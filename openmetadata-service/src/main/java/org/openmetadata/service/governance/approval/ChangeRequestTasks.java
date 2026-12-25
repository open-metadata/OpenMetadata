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

package org.openmetadata.service.governance.approval;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.GOVERNANCE_BOT;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskComment;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.FollowUps;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowUnit;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl.ApprovalOutcomeRecorder;
import org.openmetadata.service.governance.workflows.util.ChangePreviewUtils;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.tasks.TaskKinds;

/** Updates to the review task of a change request: closing it, or explaining a hold. */
@Slf4j
public final class ChangeRequestTasks {
  public static final String FOLLOW_UP = "closeReviewTask";

  /**
   * What {@link #FOLLOW_UP} is written with. {@code overriddenBy} published the request without this
   * review; {@code thenDeliver} is the request whose next revision goes to review after the close.
   */
  record ReviewClose(
      UUID taskId,
      String reason,
      WorkflowInstance.WorkflowStatus endedAs,
      String overriddenBy,
      UUID thenDeliver) {}

  private ChangeRequestTasks() {}

  /** A task that reviews a change request names the request in its payload. */
  public static boolean reviewsChangeRequest(Task task) {
    return TaskKinds.reviewsChangeRequest(task);
  }

  /** Adds a governance-bot comment to the review task, so its reviewers and requester see it. */
  static void comment(UUID taskId, String message) {
    if (taskId != null) {
      try {
        TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
        Task task = tasks.findCommittedTask(taskId);
        if (task != null) {
          tasks.addComment(
              task,
              new TaskComment()
                  .withId(UUID.randomUUID())
                  .withMessage(message)
                  .withAuthor(
                      Entity.getEntityReferenceByName(
                          Entity.USER, GOVERNANCE_BOT, Include.NON_DELETED))
                  .withCreatedAt(System.currentTimeMillis()));
        }
      } catch (Exception e) {
        LOG.warn("[ChangeRequest] Could not comment on review task {}: {}", taskId, e.getMessage());
      }
    }
  }

  /**
   * The users who can decide the review task: its assigned users and the members of its assigned
   * teams. Empty when the task cannot be read.
   */
  static Set<String> reviewersOf(UUID taskId) {
    Set<String> reviewers = new HashSet<>();
    if (taskId != null) {
      try {
        TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
        Task task = tasks.get(null, taskId, tasks.getFields("assignees"));
        listOrEmpty(task.getAssignees()).forEach(assignee -> reviewers.addAll(usersOf(assignee)));
      } catch (Exception e) {
        LOG.warn("[ChangeRequest] Could not read reviewers of task {}: {}", taskId, e.getMessage());
      }
    }
    return reviewers;
  }

  private static Set<String> usersOf(EntityReference assignee) {
    Set<String> users = new HashSet<>();
    if (Entity.TEAM.equals(assignee.getType())) {
      Team team = Entity.getEntity(Entity.TEAM, assignee.getId(), "users", Include.NON_DELETED);
      listOrEmpty(team.getUsers()).forEach(user -> users.add(user.getName()));
    } else {
      users.add(assignee.getName());
    }
    return users;
  }

  /** Rewrites the review task's proposed changes to the request's changes still under review. */
  static void refreshProposedChanges(UUID taskId, UUID changeRequestId) {
    if (taskId != null) {
      try {
        TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
        Task latest = tasks.get(null, taskId, tasks.getFields("*"));
        ChangeRequest request = ChangeRequestService.get(changeRequestId);
        EntityInterface entity =
            Entity.getEntity(request.getEntityType(), request.getEntityId(), "*", Include.ALL);
        Task desired = JsonUtils.deepCopy(latest, Task.class);
        desired.setPayload(
            ChangePreviewUtils.buildProposedChangesPayload(
                entity,
                latest.getPayload(),
                ChangeRequestService.proposedChangeDescription(changeRequestId)));
        tasks.updateWorkflowStage(latest, desired, GOVERNANCE_BOT);
      } catch (Exception e) {
        LOG.warn(
            "[ChangeRequest] Could not refresh proposed changes of task {}: {}",
            taskId,
            e.getMessage());
      }
    }
  }

  private static void recordRunEnd(
      Task task, String reason, WorkflowInstance.WorkflowStatus endedAs) {
    if (endedAs != null && task.getWorkflowInstanceId() != null) {
      WorkflowHandler.getInstance()
          .endWorkflowInstance(task.getWorkflowInstanceId(), endedAs, reason);
    }
  }

  /** As {@link #closeTask(UUID, String, WorkflowInstance.WorkflowStatus)}, then delivers {@code request}. */
  static void closeTaskThenDeliver(UUID taskId, String reason, UUID request) {
    write(
        new ReviewClose(taskId, reason, WorkflowInstance.WorkflowStatus.SUPERSEDED, null, request));
  }

  /** Closes the review task of a request {@code admin} published without review. */
  static void closeOverriddenTask(UUID taskId, String reason, String admin) {
    if (taskId != null) {
      write(new ReviewClose(taskId, reason, null, admin, null));
    }
  }

  /**
   * Closes the review task and ends the run waiting on it, once the open unit commits. A non-null
   * {@code endedAs} is recorded, with the reason, on that run's workflow instance while it is still
   * running.
   */
  static void closeTask(UUID taskId, String reason, WorkflowInstance.WorkflowStatus endedAs) {
    if (taskId != null) {
      write(new ReviewClose(taskId, reason, endedAs, null, null));
    }
  }

  private static void write(ReviewClose close) {
    FollowUps.write(FOLLOW_UP, JsonUtils.pojoToJson(close));
  }

  /**
   * The task is locked meanwhile: a reviewer resolving it finishes first, and a task they decided
   * keeps the decision and the run that carries it.
   */
  public static void closeLater(String configuration) {
    ReviewClose close = JsonUtils.readValue(configuration, ReviewClose.class);
    if (close.overriddenBy() != null) {
      // Before the close, which ends the run and the user task that names the step.
      ApprovalOutcomeRecorder.recordOverride(close.taskId(), close.overriddenBy());
    }
    WorkflowUnit.forTask(close.taskId())
        .locked(task -> closeUndecidedTask(task, close.taskId(), close.reason(), close.endedAs()));
    if (close.thenDeliver() != null) {
      ChangeRequestService.deliverOnceCommitted(close.thenDeliver());
    }
  }

  private static void closeUndecidedTask(
      Task task, UUID taskId, String reason, WorkflowInstance.WorkflowStatus endedAs) {
    TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    boolean isDecided = isDecided(task);
    // Approved is not terminal, so a decided task is left alone here rather than by its status.
    if (task != null && !isDecided) {
      recordRunEnd(task, reason, endedAs);
    }
    if (task != null && !isDecided && !TaskRepository.isTerminalStatus(task.getStatus())) {
      tasks.closeTask(task, GOVERNANCE_BOT, reason);
    }
    if (!isDecided) {
      WorkflowHandler.getInstance().terminateTaskProcessInstance(taskId, reason);
    }
  }

  private static boolean isDecided(Task task) {
    return task != null
        && task.getResolution() != null
        && task.getResolution().getType() != TaskResolutionType.Cancelled;
  }
}
