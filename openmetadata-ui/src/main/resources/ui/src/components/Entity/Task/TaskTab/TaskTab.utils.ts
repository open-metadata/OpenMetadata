/*
 *  Copyright 2026 Collate.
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
import { diffWords } from 'diff';
import { isEqual } from 'lodash';
import { Task } from '../../../../generated/entity/tasks/task';
import { EntityReference } from '../../../../generated/entity/type';
import { getUserPath } from '../../../../utils/RouterUtils';
import { getSettingsLink } from '../../../../utils/SettingsModalLinkUtils';
import {
  isBatchApprovalTask,
  isOntologyReviewTask,
} from '../../../../utils/TaskUtils';

interface TaskOwnershipFlags {
  isOwner: boolean;
  isCreator: boolean;
  isAssignee: boolean;
  isPartOfAssigneeTeam: boolean;
}

export const computeTaskOwnershipFlags = (
  owners: EntityReference[],
  task: Task,
  currentUser?: { id?: string; name?: string; teams?: EntityReference[] }
): TaskOwnershipFlags => {
  const isUserPartOfTeam = (teamId: string): boolean =>
    Boolean(currentUser?.teams?.find((team) => teamId === team.id));

  const isOwner = Boolean(
    owners?.some((owner) => isEqual(owner.id, currentUser?.id))
  );
  const isCreator = isEqual(task.createdBy?.name, currentUser?.name);
  const isAssignee = Boolean(
    task.assignees?.some((assignee) => isEqual(assignee.id, currentUser?.id))
  );
  const isPartOfAssigneeTeam = Boolean(
    task.assignees?.some((assignee) =>
      assignee.type === 'team' ? isUserPartOfTeam(assignee.id) : false
    )
  );

  return { isOwner, isCreator, isAssignee, isPartOfAssigneeTeam };
};

interface TaskEditAccessParams {
  isAdminUser: boolean;
  isAssignee: boolean;
  isOwner: boolean;
  isCreator: boolean;
  isPartOfAssigneeTeam: boolean;
  hasGlossaryReviewer?: boolean;
  isTaskClosed: boolean;
  ownersCount: number;
}

interface TaskEditAccessFlags {
  hasEditAccess: boolean;
  shouldEditAssignee: boolean;
}

// Extracted so the numerous boolean short-circuits live in their own
// complexity scope instead of TaskTabNew's render body.
export const computeTaskEditAccessFlags = ({
  isAdminUser,
  isAssignee,
  isOwner,
  isCreator,
  isPartOfAssigneeTeam,
  hasGlossaryReviewer,
  isTaskClosed,
  ownersCount,
}: TaskEditAccessParams): TaskEditAccessFlags => {
  const isOwnerWithoutReviewer = !hasGlossaryReviewer && isOwner;
  const isAssigneeTeamMemberNonCreator = isPartOfAssigneeTeam && !isCreator;
  const hasEditAccess =
    isAdminUser ||
    isAssignee ||
    isOwnerWithoutReviewer ||
    isAssigneeTeamMemberNonCreator;
  const shouldEditAssignee =
    (isCreator || hasEditAccess) && !isTaskClosed && ownersCount === 0;

  return { hasEditAccess, shouldEditAssignee };
};

interface WorkflowTaskAccessParams {
  isRequestApproval: boolean;
  hasChangeRequest: boolean;
  isStatusRequest: boolean;
  isAssignee: boolean;
  isPartOfAssigneeTeam: boolean;
  hasEditAccess: boolean;
  isCreator: boolean;
}

/**
 * Who acts on a workflow-driven task. A workflow's approval — a stage move, a held change or a
 * requested lifecycle move — is decided by its assignees: an admin or owner who is not assigned
 * gets no action, matching the server. Other workflow tasks keep the edit access of the task tab.
 */
export const computeWorkflowTaskAccess = ({
  isRequestApproval,
  hasChangeRequest,
  isStatusRequest,
  isAssignee,
  isPartOfAssigneeTeam,
  hasEditAccess,
  isCreator,
}: WorkflowTaskAccessParams) => {
  const decidedByAssignees =
    isRequestApproval || hasChangeRequest || isStatusRequest;
  const hasWorkflowAccess = decidedByAssignees
    ? isAssignee || isPartOfAssigneeTeam
    : hasEditAccess || isCreator;

  return {
    hasWorkflowAccess,
    showsWorkflowActions: !decidedByAssignees || hasWorkflowAccess,
  };
};

/** Link to the task creator's profile; build it per render (it reads the mode). */
export const getTaskCreatorLink = (task: Task): string =>
  getSettingsLink(getUserPath(task.createdBy?.name ?? ''));

/**
 * A word diff only helps while most of the text survives; a rewrite interleaves old and new
 * words into something nobody can read, so it is shown as the whole old and new text instead.
 */
export const isMostlyRewritten = (oldText: string, newText: string) => {
  const longest = Math.max(oldText.length, newText.length);
  const kept = diffWords(oldText, newText)
    .filter((part) => !part.added && !part.removed)
    .reduce((total, part) => total + part.value.length, 0);

  return longest > 0 && kept / longest < 0.5;
};

export interface TaskTabWorkflowMode {
  /** Actions come from the workflow's transitions, never the legacy accept/close. */
  isWorkflowDrivenTask: boolean;
  /** Approve and reject are dropped from the transitions offered. */
  hidesDecisions: boolean;
}

/**
 * How the task tab offers a task's actions. A voter keeps the stage's other
 * transitions (the server ignores a second vote in the same stage), and a
 * batch approval, decided item by item in the inbox, never offers a whole-task
 * decision nor falls back to the legacy actions.
 */
export const getTaskTabWorkflowMode = (
  task: Pick<Task, 'type' | 'about' | 'availableTransitions'>,
  hasVoted: boolean
): TaskTabWorkflowMode => {
  const isBatchApproval = isBatchApprovalTask(task);

  return {
    isWorkflowDrivenTask:
      isOntologyReviewTask(task) ||
      isBatchApproval ||
      Boolean(task.availableTransitions?.length),
    hidesDecisions: hasVoted || isBatchApproval,
  };
};
