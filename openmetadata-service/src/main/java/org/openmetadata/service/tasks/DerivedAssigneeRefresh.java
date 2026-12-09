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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.ApprovalStep;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowRerun;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver.WorkflowStartVariables;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Keeps the assignees an open task derived from an entity in step with that entity after its owners
 * or reviewers change, including a change it inherits from a parent: a Database's owners reach the
 * tasks of the Tables under it, a Glossary's reviewers the tasks of its terms. A task is derived
 * again only while it still holds exactly what its derivation gave, so one a person reassigned is
 * left alone (ADR:2026-12-09-derived-task-assignees-follow-the-entity):
 *
 * <ul>
 *   <li>an approval step's assignees, while they are the list its rule published, less the voters;
 *   <li>assignees copied from owners at creation, while they are the owners the entity had before
 *       the change.
 * </ul>
 */
@Slf4j
public final class DerivedAssigneeRefresh {
  private static final int PAGE_SIZE = 100;
  private static final String BEFORE_FIRST_ID = "";
  private static final String TASK_FIELDS = "assignees,about,createdBy";

  private DerivedAssigneeRefresh() {}

  /** Refreshes the open derived tasks about the changed entity and everything under it by FQN. */
  public static void refreshAfter(final AssigneeSourceChange change) {
    final TaskRepository repository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    // The consumer thread is no request thread, so nothing clears the inheritance caches it reads
    // through; the parent's change must be read as committed.
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      String afterId = BEFORE_FIRST_ID;
      List<Task> page;
      do {
        page = repository.listOpenTasksUnder(change.entityFqn(), afterId, PAGE_SIZE);
        page.stream()
            .filter(stored -> mayHoldDerivedAssignees(stored, change))
            .forEach(stored -> refreshQuietly(repository, stored, change));
        afterId = page.isEmpty() ? afterId : page.getLast().getId().toString();
      } while (page.size() == PAGE_SIZE);
    }
  }

  /**
   * A task no workflow run holds can only hold a copy of its own entity's owners, so one about
   * another entity is passed over before it is read in full. The stored row keeps only the hash of
   * what it is about; the full check runs once the task is read.
   */
  private static boolean mayHoldDerivedAssignees(
      final Task stored, final AssigneeSourceChange change) {
    return stored.getWorkflowInstanceId() != null
        || FullyQualifiedName.buildHash(change.entityFqn()).equals(stored.getAboutFqnHash());
  }

  private static void refreshQuietly(
      final TaskRepository repository, final Task stored, final AssigneeSourceChange change) {
    try {
      refresh(repository, repository.hydrateStoredTask(stored), change);
    } catch (RuntimeException e) {
      // Isolation boundary: one task failing to refresh must not stop the others, nor the event
      // that started the refresh.
      LOG.warn("Could not refresh the assignees of task {}: {}", stored.getId(), e.getMessage(), e);
    }
  }

  private static void refresh(
      final TaskRepository repository, final Task task, final AssigneeSourceChange change) {
    // Only a task a workflow run holds has a step to read; the rest skip the workflow engine.
    final Optional<ApprovalStep> step =
        task.getWorkflowInstanceId() == null
            ? Optional.empty()
            : ApprovalStepRuntime.read(task.getId());
    if (step.isPresent()) {
      // A change the task's own workflow starts on again opens a new task that supersedes this one;
      // moving this one as well would notify the new assignees twice.
      if (!WorkflowRerun.rerunsFor(task, change)) {
        refreshApprovalStep(repository, task, step.get());
      }
    } else if (copiedFromPreviousOwners(repository, task, change)) {
      refreshCopiedOwners(repository, task);
    }
  }

  private static void refreshApprovalStep(
      final TaskRepository repository, final Task task, final ApprovalStep step) {
    final DerivedAssignees derived = DerivedAssignees.of(task, step);
    if (holdsDerived(task, derived)) {
      syncStep(task, step, derived);
    } else if (holdsWhatTheRulePublished(task, step)) {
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
      ApprovalStepRuntime.apply(step, derived.links(), derived.thresholds());
      followChangeRequest(task, step, derived);
    }
  }

  /**
   * A change request decides its review by its own stored policy, capped at the reviewers who could
   * vote when the review opened; it is lowered with the step's thresholds, or the new reviewers
   * could never reach it.
   */
  private static void followChangeRequest(
      final Task task, final ApprovalStep step, final DerivedAssignees derived) {
    if (step.reviewsChangeRequest() && !derived.links().isEmpty()) {
      final int asked = derived.links().size();
      ChangeRequestService.lowerReviewThresholds(
          step.changeRequest().changeRequestId(),
          step.changeRequest().revisionNumber(),
          task.getId(),
          asked + step.votes().approvals(),
          asked + step.votes().rejections());
    }
  }

  private static boolean holdsDerived(final Task task, final DerivedAssignees derived) {
    return !derived.links().isEmpty()
        && new LinkedHashSet<>(derived.links()).equals(links(task.getAssignees()));
  }

  /**
   * The task row already holds the derived list, but the step or its change request may not, when a
   * refresh committed the row and then failed on the engine or the request: bring both in line so
   * the task keeps following the rule. The request's policy is only ever lowered, so asking again is
   * harmless.
   */
  private static void syncStep(
      final Task task, final ApprovalStep step, final DerivedAssignees derived) {
    if (!step.publishedEntityLinks().equals(new LinkedHashSet<>(derived.links()))) {
      ApprovalStepRuntime.apply(step, derived.links(), derived.thresholds());
    }
    followChangeRequest(task, step, derived);
  }

  /** Voters leave the assignees as they vote, so they are the only difference a step allows. */
  static boolean holdsWhatTheRulePublished(final Task task, final ApprovalStep step) {
    final Set<String> expected = new LinkedHashSet<>(step.publishedEntityLinks());
    expected.removeAll(step.voterEntityLinks());
    return expected.equals(links(task.getAssignees()));
  }

  /**
   * A task opened without assignees copies its own entity's own owners, so only a task about the
   * changed entity itself can hold a copy of the owners the change replaced; on any other task the
   * same users were picked by hand. An entity workflow's approval says where its list came from
   * only through the step's rule, so one opened before steps published their choice is left alone.
   */
  private static boolean copiedFromPreviousOwners(
      final TaskRepository repository, final Task task, final AssigneeSourceChange change) {
    return change.ownersChanged()
        && isAbout(task, change)
        && !TaskWorkflowLifecycleResolver.isEntityEventWorkflow(task.getWorkflowDefinitionId())
        && !Boolean.FALSE.equals(task.getUseEntityOwnerFallback())
        && !change.previousOwners().isEmpty()
        && sameAssignees(
            task.getAssignees(),
            repository.ownerAssigneesStrictly(change.previousOwners(), task.getCreatedBy()));
  }

  private static boolean isAbout(final Task task, final AssigneeSourceChange change) {
    return change.entityType().equals(task.getAbout().getType())
        && change.entityFqn().equals(task.getAbout().getFullyQualifiedName());
  }

  /**
   * The owners a task opened now would be given: the entity's own owners, as a task copies them;
   * when it has none, the owners it inherits for a task a workflow runs, which that workflow's rule
   * assigns from its owner fallback.
   */
  private static List<EntityReference> currentOwnerAssignees(
      final TaskRepository repository, final Task task) {
    List<EntityReference> owners = listOrEmpty(Entity.getOwners(task.getAbout()));
    if (owners.isEmpty() && task.getWorkflowInstanceId() != null) {
      final EntityInterface<?> about =
          Entity.getEntity(task.getAbout(), Entity.FIELD_OWNERS, Include.NON_DELETED);
      owners = listOrEmpty(about.getOwners());
    }
    return repository.ownerAssigneesStrictly(owners, task.getCreatedBy());
  }

  /**
   * A task copied from owners gets the owners now. The step that holds it, if any, follows: its
   * candidates, its published list and its thresholds, as for a step whose rule chose its list.
   */
  private static void refreshCopiedOwners(final TaskRepository repository, final Task task) {
    final List<EntityReference> owners = currentOwnerAssignees(repository, task);
    if (!owners.isEmpty() && write(repository, task, owners)) {
      mirrorTaskWorkflowAssignees(task, owners);
      final List<String> links = List.copyOf(links(owners));
      ApprovalStepRuntime.readHolding(task.getId())
          .ifPresent(
              step ->
                  ApprovalStepRuntime.apply(
                      step, links, DerivedAssignees.cappedThresholds(links, step.votes())));
    }
  }

  // A task workflow carries the task's assignees into each stage; the next stage must not bring
  // back the owners the refresh replaced.
  private static void mirrorTaskWorkflowAssignees(
      final Task task, final List<EntityReference> assignees) {
    if (task.getWorkflowInstanceId() != null) {
      WorkflowHandler.getInstance()
          .setProcessVariable(
              task.getId(), WorkflowStartVariables.TASK_ASSIGNEES, JsonUtils.pojoToJson(assignees));
    }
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
      ApprovalStepRuntime.cancelAutomaticApproval(step);
      throw e;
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
    return lockedJson != null
        && repository.runWithLockingAssigneeRead(
            () -> writeIfUnchanged(repository, snapshot, lockedJson, assignees));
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
      sorted.sort(TaskRepository.ASSIGNEE_ORDER);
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
