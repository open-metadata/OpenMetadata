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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.approval.ApprovalDecisionService;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.ApprovalStep;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.Votes;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.WorkflowRerun;
import org.openmetadata.service.governance.workflows.inheritance.ParentChange;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.FreshReadScope;

/**
 * Keeps the assignees an open task derived from an entity in step with that entity after its owners
 * or reviewers change, including a change it inherits from a parent: a Database's owners reach the
 * tasks of the Tables under it, a Glossary's reviewers the tasks of its terms. A task is derived
 * again only while it still holds exactly what its derivation gave, so one a person reassigned is
 * left alone (ADR:2026-12-09-derived-task-assignees-follow-the-entity). Only an entity workflow's
 * approval step is derived again, while its task holds the list the step's rule published, less the
 * voters.
 */
@Slf4j
public final class DerivedAssigneeRefresh {
  private static final int PAGE_SIZE = 100;
  private static final String BEFORE_FIRST_ID = "";
  private static final String TASK_FIELDS = "assignees,about,createdBy";
  // The order the task repository stores assignees in, so a refresh that moves nobody writes
  // nothing.
  private static final Comparator<EntityReference> ASSIGNEE_ORDER =
      Comparator.comparing(EntityReference::getName, Comparator.nullsLast(String::compareTo))
          .thenComparing(EntityUtil.compareEntityReferenceById);

  private DerivedAssigneeRefresh() {}

  /** Refreshes the open derived tasks about the changed entity and everything under it by FQN. */
  public static void refreshAfter(final ParentChange change) {
    final TaskRepository repository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    // The consumer thread is no request thread, so nothing clears the inheritance caches it reads
    // through; the parent's change must be read as committed.
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      String afterId = BEFORE_FIRST_ID;
      List<Task> page;
      do {
        page = repository.listOpenTasksUnder(change.entityFqn(), afterId, PAGE_SIZE);
        page.stream()
            .filter(DerivedAssigneeRefresh::mayHoldDerivedAssignees)
            .forEach(stored -> refreshQuietly(repository, stored, change));
        afterId = page.isEmpty() ? afterId : page.getLast().getId().toString();
      } while (page.size() == PAGE_SIZE);
    }
  }

  // A task no workflow run holds has no step to follow, so it is passed over before it is read.
  private static boolean mayHoldDerivedAssignees(final Task stored) {
    return stored.getWorkflowInstanceId() != null;
  }

  private static void refreshQuietly(
      final TaskRepository repository, final Task stored, final ParentChange change) {
    try {
      refresh(repository, repository.hydrateStoredTask(stored), change);
    } catch (RuntimeException e) {
      // Isolation boundary: one task failing to refresh must not stop the others, nor the event
      // that started the refresh.
      LOG.warn("Could not refresh the assignees of task {}: {}", stored.getId(), e.getMessage(), e);
    }
  }

  /**
   * Only an entity workflow's approval step follows the entity: it is the workflow that listens to
   * the entity's change events. A change the task's own workflow starts on again opens a new task
   * that supersedes this one, and moving this one as well would notify the new assignees twice.
   */
  private static void refresh(
      final TaskRepository repository, final Task task, final ParentChange change) {
    if (TaskWorkflowLifecycleResolver.isEntityEventWorkflowStrictly(
        task.getWorkflowDefinitionId())) {
      ApprovalStepRuntime.read(task.getId())
          .filter(step -> !WorkflowRerun.rerunsFor(task, change))
          .filter(DerivedAssigneeRefresh::stillUnderReview)
          .ifPresent(step -> refreshApprovalStep(repository, task, step));
    }
  }

  /**
   * A change request already decided is publishing, or has published, its edit: when that edit is
   * the owner or reviewer change that started this refresh, the step is completing with the vote
   * that decided it, so moving it would race that completion and fail the vote.
   */
  private static boolean stillUnderReview(final ApprovalStep step) {
    return !step.reviewsChangeRequest()
        || ChangeRequestService.get(step.changeRequest().changeRequestId()).getStatus()
            == ChangeRequestStatus.PENDING;
  }

  private static void refreshApprovalStep(
      final TaskRepository repository, final Task task, final ApprovalStep step) {
    final DerivedAssignees derived = DerivedAssignees.of(task, step);
    if (holdsDerived(task, derived)) {
      syncStep(task, step, derived);
    } else if (followsTheRule(task, step)) {
      switch (derived.outcome()) {
        case APPROVE_AUTOMATICALLY -> approveAutomatically(repository, task, step);
        case REASSIGN -> reassign(repository, task, step, derived);
        case KEEP -> LOG.info(
            "Task {} has nobody left to ask and a rejection decides it; left as it is",
            task.getId());
      }
    }
  }

  private static void reassign(
      final TaskRepository repository,
      final Task task,
      final ApprovalStep step,
      final DerivedAssignees derived) {
    if (write(repository, task, references(derived.links()))) {
      followStep(task, step, derived);
    }
  }

  /**
   * A change request decides its review by its own stored policy, capped at the reviewers who could
   * vote when the review opened; it follows the step's assignees, or the new reviewers could never
   * reach it.
   */
  private static void followChangeRequest(
      final Task task, final ApprovalStep step, final DerivedAssignees derived) {
    if (step.reviewsChangeRequest() && !derived.links().isEmpty()) {
      final Votes policy = DerivedAssignees.requestThresholds(derived.links(), step);
      ChangeRequestService.followReviewThresholds(
          step.changeRequest().changeRequestId(),
          step.changeRequest().revisionNumber(),
          task.getId(),
          policy.approvalThreshold(),
          policy.rejectionThreshold());
    }
  }

  // An empty list counts too: a refresh that emptied the row (strategy wait, or only the requester
  // among the admins) and then failed on the engine is found here and its step brought in line.
  static boolean holdsDerived(final Task task, final DerivedAssignees derived) {
    return new LinkedHashSet<>(derived.links()).equals(links(task.getAssignees()));
  }

  /**
   * The task row already holds the derived list, but the step may not, when a refresh committed the
   * row and then failed on the engine: bring it and its change request in line. A step that already
   * holds the list, less its voters, is left untouched, so a change that moves nobody writes
   * nothing.
   */
  private static void syncStep(
      final Task task, final ApprovalStep step, final DerivedAssignees derived) {
    if (!publishedLessVoters(step).equals(new LinkedHashSet<>(derived.links()))) {
      followStep(task, step, derived);
    }
  }

  /**
   * The change request's policy first, then the step: a failure in either leaves the step behind
   * the task row, so the next refresh finds it there and brings both in line.
   */
  private static void followStep(
      final Task task, final ApprovalStep step, final DerivedAssignees derived) {
    followChangeRequest(task, step, derived);
    ApprovalStepRuntime.apply(step, derived.links(), derived.thresholds());
  }

  private static Set<String> publishedLessVoters(final ApprovalStep step) {
    final Set<String> published = new LinkedHashSet<>(step.publishedEntityLinks());
    published.removeAll(step.voterEntityLinks());
    return published;
  }

  /**
   * The task still follows its node's rule: it holds what the rule published, or a refresh wrote it
   * last. A refresh that wrote the row and then failed on the engine leaves the step behind the row,
   * so the row alone tells the next refresh that nobody reassigned it by hand.
   */
  static boolean followsTheRule(final Task task, final ApprovalStep step) {
    return holdsWhatTheRulePublished(task, step)
        || WorkflowEventConsumer.GOVERNANCE_BOT.equals(task.getUpdatedBy());
  }

  /** Voters leave the assignees as they vote, so they are the only difference a step allows. */
  static boolean holdsWhatTheRulePublished(final Task task, final ApprovalStep step) {
    return publishedLessVoters(step).equals(links(task.getAssignees()));
  }

  /**
   * The node's empty-assignee strategy is {@code none} and nobody is left to ask, so the step is
   * approved as it would have been had it opened with nobody to ask.
   */
  private static void approveAutomatically(
      final TaskRepository repository, final Task task, final ApprovalStep step) {
    if (unchangedSinceRead(repository, task)) {
      LOG.info("Task {} has nobody left to ask; its workflow approves it", task.getId());
      resolveAutomatically(repository, task, step);
    }
  }

  // An approval is not undone, so it waits for nothing: a task decided, closed or reassigned since
  // the refresh read it is left as it now is.
  // Read inside the refresh's fresh-read scope, so neither the status nor the assignees are cached.
  private static boolean unchangedSinceRead(final TaskRepository repository, final Task read) {
    final Task current = repository.get(null, read.getId(), repository.getFields(TASK_FIELDS));
    return !TaskRepository.isTerminalStatus(current.getStatus())
        && sameAssignees(current.getAssignees(), read.getAssignees());
  }

  private static void resolveAutomatically(
      final TaskRepository repository, final Task task, final ApprovalStep step) {
    // A change request is decided by its recorded decisions, not by the task: record the automatic
    // approval as the step does when it opens with nobody to ask, so the commit publishes it.
    if (step.reviewsChangeRequest()) {
      ApprovalDecisionService.recordAutomaticApproval(
          step.changeRequest().changeRequestId(), step.changeRequest().revisionNumber());
    }
    ApprovalStepRuntime.prepareAutomaticApproval(step);
    try {
      repository.resolveTaskWithWorkflow(
          task,
          TaskWorkflowLifecycleResolver.defaultTransitionId(task, TaskResolutionType.Approved),
          TaskResolutionType.AutoApproved,
          null,
          null,
          "Approved automatically: nobody is left to ask after the owners or reviewers changed",
          WorkflowEventConsumer.GOVERNANCE_BOT);
    } catch (RuntimeException e) {
      undoAutomaticApproval(step, e);
      throw e;
    }
  }

  /**
   * Undoes an automatic approval whose resolution failed: the engine first, and only a step still
   * open has its change request's approval withdrawn, since a step the resolution completed had
   * its commit decided by it. The resolution's failure stays the one reported; anything the undo
   * fails on is attached to it.
   */
  static void undoAutomaticApproval(final ApprovalStep step, final RuntimeException failure) {
    try {
      ApprovalStepRuntime.cancelAutomaticApproval(step);
      if (step.reviewsChangeRequest()) {
        ApprovalDecisionService.withdrawAutomaticApproval(
            step.changeRequest().changeRequestId(), step.changeRequest().revisionNumber());
      }
    } catch (RuntimeException undoFailed) {
      failure.addSuppressed(undoFailed);
    }
  }

  /** Writes the assignees unless the task already has them; true when they were written. */
  private static boolean write(
      final TaskRepository repository, final Task task, final List<EntityReference> assignees) {
    return !sameAssignees(task.getAssignees(), assignees)
        && repository.executeInTransaction(() -> writeLocked(repository, task, assignees));
  }

  /**
   * Writes under the task's row lock, and only while the task is as the refresh read it: still open
   * and with the assignees the new ones were derived against. A concurrent reassignment wins.
   */
  private static boolean writeLocked(
      final TaskRepository repository, final Task snapshot, final List<EntityReference> assignees) {
    final UUID taskId = snapshot.getId();
    final String lockedJson =
        repository.getDao().findJsonByIdForUpdate(taskId, Include.NON_DELETED);
    // The row lock is this transaction's first read, so the assignee read that follows sees every
    // reassignment committed before the lock, and a concurrent one waits for it.
    return lockedJson != null && writeIfUnchanged(repository, snapshot, lockedJson, assignees);
  }

  private static boolean writeIfUnchanged(
      final TaskRepository repository,
      final Task snapshot,
      final String lockedJson,
      final List<EntityReference> assignees) {
    final Task original = repository.getDao().jsonToEntity(lockedJson, snapshot.getId());
    repository.setFieldsInternal(original, repository.getFields(TASK_FIELDS));
    final boolean unchanged =
        !TaskRepository.isTerminalStatus(original.getStatus())
            && sameAssignees(original.getAssignees(), snapshot.getAssignees());
    if (unchanged) {
      final Task updated = JsonUtils.deepCopy(original, Task.class);
      final List<EntityReference> sorted = new ArrayList<>(assignees);
      sorted.sort(ASSIGNEE_ORDER);
      updated.setAssignees(sorted);
      repository.writeDerivedAssignees(original, updated);
    }
    return unchanged;
  }

  static boolean sameAssignees(
      final List<EntityReference> current, final List<EntityReference> derived) {
    return ids(current).equals(ids(derived));
  }

  private static Set<UUID> ids(final List<EntityReference> references) {
    final Set<UUID> ids = new LinkedHashSet<>();
    listOrEmpty(references).stream().map(EntityReference::getId).forEach(ids::add);
    return Set.copyOf(ids);
  }

  private static Set<String> links(final List<EntityReference> references) {
    final Set<String> links = new LinkedHashSet<>();
    listOrEmpty(references)
        .forEach(
            reference ->
                links.add(
                    new MessageParser.EntityLink(
                            reference.getType(), reference.getFullyQualifiedName())
                        .getLinkString()));
    return links;
  }

  private static List<EntityReference> references(final List<String> links) {
    return links.stream().map(DerivedAssigneeRefresh::reference).flatMap(Optional::stream).toList();
  }

  private static Optional<EntityReference> reference(final String link) {
    Optional<EntityReference> reference;
    try {
      final MessageParser.EntityLink entityLink = MessageParser.EntityLink.parse(link);
      reference =
          Optional.of(
              Entity.getEntityReferenceByName(
                  entityLink.getEntityType(), entityLink.getEntityFQN(), Include.NON_DELETED));
    } catch (EntityNotFoundException e) {
      LOG.debug("Derived assignee {} no longer exists", link);
      reference = Optional.empty();
    }
    return reference;
  }
}
