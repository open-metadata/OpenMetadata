/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

/**
 * Official TaskFeedCardFromTask footer quick-resolve helpers:
 * canQuickResolve, getHasTaskEditAccess, getTransition, the approve/
 * reject newValue, and the list-footer visibility gates. Resolve still
 * goes through the already-present resolveTask client and official
 * getTaskResolveBody — this module does not invent a tasks API.
 */
import { isRecognizerFeedbackTask } from '@/catalog/recognizerFeedback';
import { getTaskResolveBody, isOntologyReviewTask } from '@/catalog/taskResolve';
import { normalizeTaskSuggestion } from '@/catalog/taskSuggestions';
import type {
  CollaborationTask,
  ResolveTaskRequest,
  TaskAvailableTransition,
} from '@/types/collaboration';

export type TaskFeedCardResolutionType = 'Approved' | 'Rejected';

export interface TaskFeedCardActor {
  id?: string;
  name?: string;
  isAdmin?: boolean;
  teams?: Array<{ id?: string; name?: string }>;
}

const APPROVAL_REQUEST_TYPES = new Set(['GlossaryApproval', 'RequestApproval']);
const TERMINAL_TASK_STATUSES = new Set([
  'Approved',
  'Rejected',
  'Completed',
  'Cancelled',
  'Failed',
]);

export function isTagsTaskType(taskType?: string): boolean {
  return taskType === 'TagUpdate';
}

export function isDescriptionTaskType(taskType?: string): boolean {
  return taskType === 'DescriptionUpdate';
}

export function isTaskTestCaseResult(task: CollaborationTask): boolean {
  return task.type === 'TestCaseResolution';
}

export function isTaskApprovalRequest(task: CollaborationTask): boolean {
  return APPROVAL_REQUEST_TYPES.has(task.type ?? '');
}

export function isApprovalWorkflowTask(task: CollaborationTask): boolean {
  return isTaskApprovalRequest(task) || isRecognizerFeedbackTask(task);
}

/** Official TaskFeedCardFromTask canQuickResolve. */
export function canQuickResolve(task: CollaborationTask): boolean {
  return task.status === 'Open' && !isOntologyReviewTask(task);
}

/**
 * Official TaskNavigationUtils.isTaskPendingFurtherApproval: a resolve
 * that left the task out of a terminal status (a vote, not a close).
 */
export function isTaskPendingFurtherApproval(task?: CollaborationTask): boolean {
  return Boolean(task) && !TERMINAL_TASK_STATUSES.has(task?.status ?? '');
}

/**
 * Official TaskFeedCardFromTask getHasTaskEditAccess: an admin on a
 * non-approval task, an assignee, or a member of an assignee team who
 * is not also the creator. Creator is compared by name; assignee and
 * team membership are compared by id, as official does.
 */
export function getHasTaskEditAccess(
  task: CollaborationTask,
  actor?: TaskFeedCardActor | null,
): boolean {
  const isAdminNonApproval = Boolean(actor?.isAdmin) && !isTaskApprovalRequest(task);
  const isAssignee = Boolean(
    actor?.id && task.assignees?.some((assignee) => assignee.id === actor.id),
  );
  const isCreator = Boolean(actor?.name && task.createdBy?.name === actor.name);
  const isPartOfAssigneeTeam = Boolean(
    actor?.teams?.length &&
      task.assignees?.some(
        (assignee) =>
          assignee.type === 'team' &&
          Boolean(assignee.id) &&
          actor.teams?.some((team) => team.id === assignee.id),
      ),
  );
  return isAdminNonApproval || isAssignee || (isPartOfAssigneeTeam && !isCreator);
}

/** Official TaskFeedCardFromTask getTransition. */
export function getTaskFeedCardTransition(
  task: CollaborationTask,
  resolutionType: TaskFeedCardResolutionType,
): TaskAvailableTransition | undefined {
  return (
    task.availableTransitions?.find((transition) => transition.resolutionType === resolutionType) ??
    task.availableTransitions?.find((transition) =>
      resolutionType === 'Rejected' ? transition.id === 'reject' : transition.id === 'approve',
    )
  );
}

export function shouldShowQuickResolveActions(
  task: CollaborationTask,
  actor?: TaskFeedCardActor | null,
): boolean {
  const suggestion = normalizeTaskSuggestion(task);
  return (
    !isTaskTestCaseResult(task) &&
    getHasTaskEditAccess(task, actor) &&
    !suggestion.isSuggestionEmpty &&
    canQuickResolve(task)
  );
}

export type QuickResolveBuild =
  | { ok: true; body: ResolveTaskRequest }
  | { ok: false; missingField: 'tag-plural' | 'description' };

/**
 * Official onTaskResolve / onTaskReject newValue + getTaskResolveBody.
 * A non-approval task with an empty suggestion is refused with the
 * official field-text-is-required message (the footer also hides the
 * buttons in that case). Approval-workflow tasks resolve to the
 * approved/rejected sentinel.
 */
export function buildTaskFeedCardResolveBody(
  task: CollaborationTask,
  resolutionType: TaskFeedCardResolutionType,
): QuickResolveBuild {
  const suggestedValue = normalizeTaskSuggestion(task).suggestedValue;
  const isApproval = isApprovalWorkflowTask(task);
  if (resolutionType === 'Approved' && !isApproval && !suggestedValue) {
    return {
      ok: false,
      missingField: isTagsTaskType(task.type) ? 'tag-plural' : 'description',
    };
  }

  let newValue: string;
  if (resolutionType === 'Rejected') {
    newValue = isApproval ? 'rejected' : '';
  } else if (isTagsTaskType(task.type)) {
    newValue = suggestedValue || '[]';
  } else {
    newValue = isApproval ? 'approved' : (suggestedValue ?? '');
  }

  const transitionId = getTaskFeedCardTransition(task, resolutionType)?.id;
  return {
    ok: true,
    body: getTaskResolveBody(task, {
      ...(transitionId ? { transitionId } : {}),
      resolutionType,
      newValue,
    }),
  };
}
