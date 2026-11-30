/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import type { GetTaskCountsQuery, TaskCount } from '@/api/tasks';

/**
 * Official ActivityFeedTabs (ActivityFeedTab.interface.ts).
 * URL `subTab` values on `/.../activity_feed/:subTab`.
 */
export enum ActivityFeedTabs {
  ALL = 'all',
  MENTIONS = 'mentions',
  TASKS = 'tasks',
}

/**
 * Official ActivityFeedLayoutType. Entity pages use THREE_PANEL
 * (All + Tasks in the left rail). User pages use TWO_PANEL (no left
 * rail; Mentions / My Tasks toggle lives on the Tasks tab).
 */
export enum ActivityFeedLayoutType {
  TWO_PANEL = 'TWO_PANEL',
  THREE_PANEL = 'THREE_PANEL',
}

/**
 * Official ActivityFeedProvider TASK_LIST_FIELDS. The shared product
 * list default omits comments/payload; the activity-feed tasks list
 * uses this official field set so TaskListV1 / TaskTabNew see payload
 * and comments without changing other list callers.
 */
export const ACTIVITY_FEED_TASK_LIST_FIELDS =
  'assignees,createdBy,about,comments,payload';

/** Official TaskStatusGroup (rest/tasksAPI.ts), used by the Tasks filter bar. */
export enum TaskStatusGroup {
  Open = 'open',
  Active = 'active',
  Closed = 'closed',
}

/**
 * Official getTaskCountParams for an entity page (not a user profile):
 * `{ aboutEntity: fqn, view: 'entity', domain? }`.
 */
export function getEntityTaskCountParams(
  fqn: string,
  domain?: string,
): GetTaskCountsQuery {
  return {
    aboutEntity: fqn,
    view: 'entity',
    ...(domain ? { domain } : {}),
  };
}

/**
 * Official ActivityFeedTab maps the Tasks closed badge to
 * `taskCounts.completed`, not a distinct `closed` field.
 */
export function closedTaskCount(counts: TaskCount | undefined): number {
  return counts?.completed ?? 0;
}

export function openTaskCount(counts: TaskCount | undefined): number {
  return counts?.open ?? 0;
}

/**
 * Official ActivityFeedTab reads URL `subTab` and defaults to `all`.
 */
export function resolveActivityFeedSubTab(
  subTab?: string | string[] | null,
  fallback: ActivityFeedTabs = ActivityFeedTabs.ALL,
): ActivityFeedTabs {
  const value = Array.isArray(subTab) ? subTab[0] : subTab;
  if (value === ActivityFeedTabs.TASKS) {
    return ActivityFeedTabs.TASKS;
  }
  if (value === ActivityFeedTabs.MENTIONS) {
    return ActivityFeedTabs.MENTIONS;
  }
  if (value === ActivityFeedTabs.ALL) {
    return ActivityFeedTabs.ALL;
  }
  return fallback;
}
