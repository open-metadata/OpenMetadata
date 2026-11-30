/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { getEncodedFqn, getEntityDetailsPath } from '@/utils/fqnPaths';

/** Official ActivityFeedTabs.TASKS */
export const ACTIVITY_FEED_TASKS_SUBTAB = 'tasks';

/**
 * Official getRequestTagsPath / getUpdateTagsPath (TaskNavigationUtils.ts).
 */
export function getRequestTagsPath(
  entityType: string,
  entityFqn: string,
  field?: string,
  value?: string,
): { path: string; query?: Record<string, string> } {
  return buildTagTaskPath('/request-tags', entityType, entityFqn, field, value);
}

export function getUpdateTagsPath(
  entityType: string,
  entityFqn: string,
  field?: string,
  value?: string,
): { path: string; query?: Record<string, string> } {
  return buildTagTaskPath('/update-tags', entityType, entityFqn, field, value);
}

function buildTagTaskPath(
  prefix: string,
  entityType: string,
  entityFqn: string,
  field?: string,
  value?: string,
): { path: string; query?: Record<string, string> } {
  const path = `${prefix}/${entityType}/${getEncodedFqn(entityFqn)}`;
  if (field !== undefined && value !== undefined) {
    return { path, query: { field, value } };
  }
  return { path };
}

/**
 * Official getEntityTasksPath: the activity-feed tasks subtab of the
 * entity, or `/glossary/:fqn/activity_feed/tasks` for glossary terms.
 */
export function getEntityTasksPath(entityType: string, entityFqn: string): string {
  if (entityType === 'glossary' || entityType === 'glossaryTerm') {
    return `/glossary/${getEncodedFqn(entityFqn)}/activity_feed/${ACTIVITY_FEED_TASKS_SUBTAB}`;
  }
  return getEntityDetailsPath(entityType, entityFqn, 'activity_feed', ACTIVITY_FEED_TASKS_SUBTAB);
}
