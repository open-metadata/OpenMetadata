/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

/**
 * Official ActivityFeedProvider.getFeedData / getTaskData / fetchTaskList
 * scope helpers (ActivityFeedProvider.utils.ts + ActivityFeedProvider.tsx)
 * and official ActivityFeedTab getTaskCountParams.
 */
import type { GetTaskCountsQuery, ListMyAssignedTasksQuery, ListTasksQuery } from '@/api/tasks';
import { getEntityFeedLink, getEntityUserLink } from '@/utils/entityLink';
import { ACTIVITY_FEED_TASK_LIST_FIELDS, TaskStatusGroup } from './activityFeedTabs';

/** Official FeedFilter (enums/mydata.enum.ts). */
export enum FeedFilter {
  ALL = 'ALL',
  OWNER = 'OWNER',
  FOLLOWS = 'FOLLOWS',
  MENTIONS = 'MENTIONS',
  ASSIGNED_BY = 'ASSIGNED_BY',
  ASSIGNED_TO = 'ASSIGNED_TO',
  OWNER_OR_FOLLOWS = 'OWNER_OR_FOLLOWS',
}

/** Official ConversationFilterType (generated/type/conversationFilterType.ts). */
export enum ConversationFilterType {
  Follows = 'FOLLOWS',
  Mentions = 'MENTIONS',
  Owner = 'OWNER',
  OwnerOrFollows = 'OWNER_OR_FOLLOWS',
}

export const ENTITY_TYPE_USER = 'user';

export interface ActivityFeedCurrentUser {
  id?: string;
  name?: string;
  fullyQualifiedName?: string;
  isAdmin?: boolean;
}

export const getConversationFilterType = (filter?: FeedFilter) => {
  switch (filter) {
    case FeedFilter.OWNER:
      return ConversationFilterType.Owner;
    case FeedFilter.FOLLOWS:
      return ConversationFilterType.Follows;
    case FeedFilter.MENTIONS:
      return ConversationFilterType.Mentions;
    case FeedFilter.OWNER_OR_FOLLOWS:
      return ConversationFilterType.OwnerOrFollows;
    default:
      return undefined;
  }
};

export const getConversationsUserId = (
  entityType: string | undefined,
  feedFilterType: FeedFilter,
  user: string | undefined,
  currentUserId: string | undefined,
): string | undefined => {
  if (entityType === ENTITY_TYPE_USER) {
    return user;
  }
  if (feedFilterType !== FeedFilter.ALL) {
    return currentUserId;
  }
  return undefined;
};

export const getConversationsEntityLink = (entityType: string | undefined, fqn: string | undefined) =>
  entityType !== ENTITY_TYPE_USER && fqn ? getEntityFeedLink(entityType, fqn) : undefined;

export const getConversationsFilterType = (feedFilterType: FeedFilter, userId: string | undefined) =>
  getConversationFilterType(feedFilterType) ?? (userId ? ConversationFilterType.OwnerOrFollows : undefined);

export const isOwnProfile = (
  entityType: string | undefined,
  fqn: string | undefined,
  currentUser: ActivityFeedCurrentUser | undefined,
) =>
  entityType === ENTITY_TYPE_USER &&
  Boolean(fqn) &&
  [currentUser?.fullyQualifiedName, currentUser?.name].includes(fqn);

/** Official ActivityFeedTab feedFilter memo. */
export const getActivityFeedFilter = ({
  isUserEntity,
  isAdminUser,
  currentUser,
  fqn,
  activeTab,
}: {
  isUserEntity: boolean;
  isAdminUser: boolean;
  currentUser: ActivityFeedCurrentUser | undefined;
  fqn: string;
  activeTab: string;
}): FeedFilter | undefined => {
  const currentFilter =
    isAdminUser &&
    [currentUser?.name, currentUser?.fullyQualifiedName].includes(fqn) &&
    activeTab !== 'tasks'
      ? FeedFilter.ALL
      : FeedFilter.OWNER_OR_FOLLOWS;
  const filter = isUserEntity ? currentFilter : undefined;
  return activeTab === 'mentions' ? FeedFilter.MENTIONS : filter;
};

/** Official ActivityFeedTab getTaskCountParams. */
export const getTaskCountParams = ({
  isUserEntity,
  isCurrentUserProfile,
  fqn,
}: {
  isUserEntity: boolean;
  isCurrentUserProfile: boolean;
  fqn: string;
}): GetTaskCountsQuery => {
  if (!isUserEntity) {
    return { aboutEntity: fqn, view: 'entity' };
  }
  return isCurrentUserProfile ? { view: 'visible' } : { assignee: fqn };
};

export const getUserCountConversationLink = (fqn: string) => getEntityUserLink(fqn);

export type TaskListScope = {
  feedFilterType: FeedFilter;
  entityType?: string;
  fqn?: string;
  currentUser: ActivityFeedCurrentUser | undefined;
  taskStatusGroup?: TaskStatusGroup;
};

const mentionedTaskParams = ({ entityType, fqn, currentUser }: TaskListScope) => ({
  mentionedUser: currentUser?.fullyQualifiedName ?? currentUser?.name,
  aboutEntity: entityType !== ENTITY_TYPE_USER && fqn ? fqn : undefined,
});

const otherUserTaskParams = ({ feedFilterType, fqn, currentUser, taskStatusGroup }: TaskListScope) => {
  const assigneeFqn = fqn || currentUser?.fullyQualifiedName || currentUser?.name;
  const isCreatedByFilter = feedFilterType === FeedFilter.ASSIGNED_BY;
  return {
    statusGroup: taskStatusGroup,
    assignee: isCreatedByFilter ? undefined : assigneeFqn,
    createdBy: isCreatedByFilter ? assigneeFqn : undefined,
  };
};

export type TaskListRequest =
  | { kind: 'assigned' | 'created' | 'visible'; query: ListMyAssignedTasksQuery }
  | { kind: 'list'; query: ListTasksQuery };

/**
 * Official fetchTaskList: picks the official endpoint and params for the
 * current activity-feed scope. The caller issues the matching official client.
 */
export const getTaskListRequest = (
  scope: TaskListScope,
  page: { after?: string; limit?: number } = {},
): TaskListRequest => {
  const common = { ...page, fields: ACTIVITY_FEED_TASK_LIST_FIELDS };
  const { feedFilterType, entityType, fqn, taskStatusGroup } = scope;
  const scoped = { statusGroup: taskStatusGroup, ...common };

  if (feedFilterType === FeedFilter.MENTIONS) {
    return { kind: 'list', query: { ...mentionedTaskParams(scope), ...scoped } };
  }
  if (isOwnProfile(entityType, fqn, scope.currentUser)) {
    const kind =
      feedFilterType === FeedFilter.ASSIGNED_BY
        ? 'created'
        : feedFilterType === FeedFilter.ASSIGNED_TO
          ? 'assigned'
          : 'visible';
    return { kind, query: scoped };
  }
  if (entityType === ENTITY_TYPE_USER) {
    return { kind: 'list', query: { ...otherUserTaskParams(scope), ...common } };
  }
  if (entityType && fqn) {
    return { kind: 'list', query: { aboutEntity: fqn, ...scoped } };
  }
  const kind =
    feedFilterType === FeedFilter.ASSIGNED_BY
      ? 'created'
      : feedFilterType === FeedFilter.ASSIGNED_TO
        ? 'assigned'
        : 'visible';
  return { kind, query: scoped };
};
