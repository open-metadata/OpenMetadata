/*
 *  Copyright 2024 Collate.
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
import { EntityType } from '../enums/entity.enum';
import { ResolveTask } from '../generated/api/tasks/resolveTask';
import {
  Task,
  TaskStatus as TaskEntityStatus,
  TaskType,
} from '../generated/entity/tasks/task';
import ontologyExplorerClassBase from './OntologyExplorerClassBase';

export const isOntologyReviewTask = (
  task: Pick<Task, 'type' | 'about'>
): boolean =>
  task.type === TaskType.RequestApproval &&
  task.about?.type === 'ontologyRelease';

/**
 * One task holding many entities a workflow run asks to approve. Reviewers
 * decide its items one by one, so the task itself is never approved or rejected
 * as a whole.
 */
export const isBatchApprovalTask = (task: Pick<Task, 'type'>): boolean =>
  task.type === TaskType.BatchApproval;

/** Approve and Reject wait until the review panel, where there is one, has loaded the release. */
export const isAwaitingReviewPanel = (
  task: Pick<Task, 'id' | 'type' | 'about'>,
  readyTaskId: string | undefined
): boolean =>
  isOntologyReviewTask(task) &&
  ontologyExplorerClassBase.getReviewPanel() !== null &&
  readyTaskId !== task.id;

export const getTaskResolveBody = (
  task: Task,
  body: ResolveTask
): ResolveTask => {
  if (!isOntologyReviewTask(task)) {
    return body;
  }

  // A native review votes on server-captured content; it cannot edit that content.
  return {
    transitionId: body.transitionId,
    resolutionType: body.resolutionType,
    comment: body.comment,
  };
};

/**
 * Check if a task is closed (any terminal status)
 */
export const isTaskClosed = (status?: TaskEntityStatus): boolean => {
  return (
    status === TaskEntityStatus.Completed ||
    status === TaskEntityStatus.Approved ||
    status === TaskEntityStatus.Rejected ||
    status === TaskEntityStatus.Cancelled
  );
};

/**
 * Get the entity type from a task's about reference
 */
export const getTaskEntityType = (
  task: Pick<Task, 'about'>
): EntityType | undefined => {
  if (!task.about?.type) {
    return undefined;
  }

  return task.about.type as EntityType;
};

/**
 * Get the entity FQN from a task's about reference
 */
export const getTaskEntityFQN = (
  task: Pick<Task, 'about'>
): string | undefined => {
  return task.about?.fullyQualifiedName;
};

/**
 * Get the detail path for a task
 */
export const getTaskDetailPath = (
  task: Pick<Task, 'id' | 'type' | 'about' | 'taskId'>
): string => {
  const entityType = getTaskEntityType(task);
  const entityFQN = getTaskEntityFQN(task);

  if (!entityType || !entityFQN || isOntologyReviewTask(task)) {
    return `/tasks/${task.id}`;
  }

  return `/${entityType}/${encodeURIComponent(entityFQN)}/activity_feed/tasks/${
    task.taskId
  }`;
};

export const getTaskStatusIconClassName = (isOpen: boolean) =>
  isOpen ? 'tw:text-utility-success-600' : 'tw:text-utility-blue-700';
