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

import { ActivityFeedTabs } from '../components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.interface';
import {
  PLACEHOLDER_ROUTE_ENTITY_TYPE,
  PLACEHOLDER_ROUTE_FQN,
  ROUTES,
} from '../constants/constants';
import { EntityTabs, EntityType } from '../enums/entity.enum';
import { TestCasePageTabs } from '../enums/TestSuite.enum';
import { TaskType } from '../generated/entity/tasks/task';
import { TaskEntityStatus, type Task as TaskEntity } from '../rest/tasksAPI';
import {
  getEntityDetailsPath,
  getGlossaryTermDetailsPath,
  getTestCaseDetailPagePath,
  getUserPath,
} from './RouterUtils';
import {
  getSettingsHashForHref,
  getSettingsLink,
} from './SettingsModalLinkUtils';
import { getEncodedFqn } from './StringUtils';
import { getTaskDetailPath, isOntologyReviewTask } from './TaskUtils';
import { getWorkflowDefinitionDetailPath } from './WorkflowRouterUtils';

export const TASK_ENTITIES = [
  EntityType.TABLE,
  EntityType.DASHBOARD,
  EntityType.TOPIC,
  EntityType.PIPELINE,
  EntityType.MLMODEL,
  EntityType.CONTAINER,
  EntityType.DATABASE,
  EntityType.DATABASE_SCHEMA,
  EntityType.DASHBOARD_DATA_MODEL,
  EntityType.STORED_PROCEDURE,
  EntityType.SEARCH_INDEX,
  EntityType.GLOSSARY,
  EntityType.GLOSSARY_TERM,
  EntityType.API_COLLECTION,
  EntityType.API_ENDPOINT,
  EntityType.METRIC,
  EntityType.DATA_PRODUCT,
];

export const getKnowledgeCenterPagePath = (
  pageFQN: string,
  tab: string,
  subTab: string
) => {
  const encodedFqn = getEncodedFqn(pageFQN);

  // Articles live under the Context Center; /knowledge-center/<fqn> is not a registered route.
  return `${ROUTES.CONTEXT_CENTER_ARTICLES}/${encodedFqn}/${tab}/${subTab}`;
};

/** The tasks tab of an asset, where the asset's tasks are opened. */
export const getEntityTasksPath = (
  entityType: EntityType,
  entityFqn: string
) => {
  if (entityType === EntityType.TEST_CASE) {
    return getTestCaseDetailPagePath(entityFqn, TestCasePageTabs.ISSUES);
  } else if (entityType === EntityType.USER) {
    return getUserPath(
      entityFqn,
      EntityTabs.ACTIVITY_FEED,
      ActivityFeedTabs.TASKS
    );
  } else if (
    [EntityType.GLOSSARY, EntityType.GLOSSARY_TERM].includes(entityType)
  ) {
    return getGlossaryTermDetailsPath(
      entityFqn,
      EntityTabs.ACTIVITY_FEED,
      ActivityFeedTabs.TASKS
    );
  } else if (entityType === EntityType.WORKFLOW_DEFINITION) {
    // A workflow definition has no Activity Feed; its tasks (a batch approval)
    // link to the workflow itself.
    return getWorkflowDefinitionDetailPath(entityFqn);
  } else if (entityType === EntityType.KNOWLEDGE_PAGE) {
    return getKnowledgeCenterPagePath(
      entityFqn,
      EntityTabs.ACTIVITY_FEED,
      ActivityFeedTabs.TASKS
    );
  }

  return getEntityDetailsPath(
    entityType as EntityType,
    entityFqn,
    EntityTabs.ACTIVITY_FEED,
    ActivityFeedTabs.TASKS
  );
};

export const getTaskDetailPathFromTask = (task: TaskEntity) =>
  isOntologyReviewTask(task)
    ? getTaskDetailPath(task)
    : getEntityTasksPath(
        (task.about?.type as EntityType) ?? '',
        task.about?.fullyQualifiedName ?? ''
      );

/**
 * Where a task's asset lives, for a task that may not name one: an incident
 * carries no `about`, only the failing test case's FQN, which the caller
 * derives from its description. Empty when neither is available.
 *
 * Routing knowledge stays here rather than in the inbox's components, which
 * have no business importing a page's tab enum.
 */
export const getTaskAboutPath = (
  task: TaskEntity,
  incidentTestCaseFqn: string
): string => {
  if (task.about?.fullyQualifiedName) {
    return getTaskDetailPathFromTask(task);
  }

  // A bare word is not an FQN, so it cannot address a test case page.
  return incidentTestCaseFqn.includes('.')
    ? getTestCaseDetailPagePath(incidentTestCaseFqn, TestCasePageTabs.ISSUES)
    : '';
};

export const getTaskDisplayId = (taskId?: string) => {
  if (!taskId) {
    return '';
  }

  const matchedTaskId = /^TASK-0*([0-9]+)$/.exec(taskId);

  return matchedTaskId?.[1] ?? taskId;
};

export const isTaskTerminalStatus = (status?: TaskEntityStatus) =>
  [
    TaskEntityStatus.Approved,
    TaskEntityStatus.Rejected,
    TaskEntityStatus.Completed,
    TaskEntityStatus.Cancelled,
    TaskEntityStatus.Failed,
  ].includes(status as TaskEntityStatus);

export const isTaskPendingFurtherApproval = (task?: TaskEntity) =>
  Boolean(task) && !isTaskTerminalStatus(task?.status);

/** Votes counted in the task's current stage; an earlier stage's vote does not decide this one. */
export const getCurrentStageVotes = (task?: TaskEntity) =>
  (task?.reviewVotes ?? []).filter(
    (vote) => vote.stage === task?.workflowStageId
  );

export const hasVotedInCurrentStage = (
  task?: TaskEntity,
  user?: { id?: string }
) =>
  Boolean(user?.id) &&
  getCurrentStageVotes(task).some((vote) => vote.voter.id === user?.id);

/**
 * A workflow approval, and every status request, is decided by its assignees
 * only (the server refuses anyone else), so the ResolveTask permission alone
 * does not let a reviewer act.
 */
export const isDecidedByAssignees = (task: TaskEntity) =>
  task.type === TaskType.StatusUpdate ||
  (Boolean(task.workflowInstanceId) &&
    (task.type === TaskType.RequestApproval ||
      typeof task.payload?.changeRequestId === 'string'));

/**
 * Whether the assignee rule lets the viewer decide: any task that is not a
 * workflow approval, or one assigned to the viewer directly or through a team.
 */
export const isAllowedDecider = (
  task: TaskEntity,
  currentUserIds: ReadonlySet<string>
) =>
  !isDecidedByAssignees(task) ||
  (task.assignees ?? []).some((assignee) => currentUserIds.has(assignee.id));

export const getRequestDescriptionPath = (
  entityType: string,
  entityFqn: string,
  field?: string,
  value?: string
) => {
  let pathname = ROUTES.REQUEST_DESCRIPTION;
  pathname = pathname
    .replace(PLACEHOLDER_ROUTE_ENTITY_TYPE, entityType)
    .replace(PLACEHOLDER_ROUTE_FQN, getEncodedFqn(entityFqn));
  const searchParams = new URLSearchParams();

  if (field !== undefined && value !== undefined) {
    searchParams.append('field', field);
    searchParams.append('value', value);
  }

  return { pathname, search: searchParams.toString() };
};

export const getRequestTagsPath = (
  entityType: string,
  entityFqn: string,
  field?: string,
  value?: string
) => {
  let pathname = ROUTES.REQUEST_TAGS;
  pathname = pathname
    .replace(PLACEHOLDER_ROUTE_ENTITY_TYPE, entityType)
    .replace(PLACEHOLDER_ROUTE_FQN, getEncodedFqn(entityFqn));
  const searchParams = new URLSearchParams();

  if (field !== undefined && value !== undefined) {
    searchParams.append('field', field);
    searchParams.append('value', value);
  }

  return { pathname, search: searchParams.toString() };
};

export const getUpdateDescriptionPath = (
  entityType: string,
  entityFqn: string,
  field?: string,
  value?: string
) => {
  let pathname = ROUTES.UPDATE_DESCRIPTION;
  pathname = pathname
    .replace(PLACEHOLDER_ROUTE_ENTITY_TYPE, entityType)
    .replace(PLACEHOLDER_ROUTE_FQN, getEncodedFqn(entityFqn));
  const searchParams = new URLSearchParams();

  if (field !== undefined && value !== undefined) {
    searchParams.append('field', field);
    searchParams.append('value', value);
  }

  return { pathname, search: searchParams.toString() };
};

export const getUpdateTagsPath = (
  entityType: string,
  entityFqn: string,
  field?: string,
  value?: string
) => {
  let pathname = ROUTES.UPDATE_TAGS;
  pathname = pathname
    .replace(PLACEHOLDER_ROUTE_ENTITY_TYPE, entityType)
    .replace(PLACEHOLDER_ROUTE_FQN, getEncodedFqn(entityFqn));
  const searchParams = new URLSearchParams();

  if (field !== undefined && value !== undefined) {
    searchParams.append('field', field);
    searchParams.append('value', value);
  }

  return { pathname, search: searchParams.toString() };
};

/**
 * A task path (`getEntityTasksPath`, `getTaskDetailPathFromTask`,
 * `getTaskAboutPath`) as a link for the current mode: a task about a user
 * opens the settings modal in AI mode, which serves no `/users` page; every
 * other path is returned unchanged. Reads the mode and search, so call it at
 * click or render time, never inside a memo.
 * ADR:2026-10-21-settings-pages-are-classic-only
 */
export const resolveTaskLink = (path: string): string =>
  path && getSettingsHashForHref(path) !== undefined
    ? getSettingsLink(path)
    : path;
