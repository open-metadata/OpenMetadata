/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import { ACTIVITY_FEED_TASK_LIST_FIELDS, TaskStatusGroup } from './activityFeedTabs';
import {
  ConversationFilterType,
  ENTITY_TYPE_USER,
  FeedFilter,
  getActivityFeedFilter,
  getConversationsEntityLink,
  getConversationsFilterType,
  getConversationsUserId,
  getTaskCountParams,
  getTaskListRequest,
  getUserCountConversationLink,
  isOwnProfile,
} from './activityFeedScope';

describe('official activity-feed user/entity scope helpers', () => {
  it('maps official listConversations userId / filterType / entityLink', () => {
    expect(getConversationsUserId(ENTITY_TYPE_USER, FeedFilter.OWNER_OR_FOLLOWS, 'u-profile', 'u-me')).toBe(
      'u-profile',
    );
    expect(getConversationsUserId('table', FeedFilter.MENTIONS, 'u-profile', 'u-me')).toBe('u-me');
    expect(getConversationsUserId('table', FeedFilter.ALL, 'u-profile', 'u-me')).toBeUndefined();
    expect(getConversationsEntityLink(ENTITY_TYPE_USER, 'alice')).toBeUndefined();
    expect(getConversationsEntityLink('table', 'svc.db.orders')).toBe('<#E::table::svc.db.orders>');
    expect(getConversationsFilterType(FeedFilter.MENTIONS, 'u1')).toBe(ConversationFilterType.Mentions);
    expect(getConversationsFilterType(FeedFilter.ALL, 'u1')).toBe(ConversationFilterType.OwnerOrFollows);
    expect(getConversationsFilterType(FeedFilter.ALL, undefined)).toBeUndefined();
    expect(getUserCountConversationLink('alice')).toBe('<#E::user::alice>');
  });

  it('picks official task-count and task-list scopes for own vs other user vs entity', () => {
    const me = { id: 'u1', name: 'alice', fullyQualifiedName: 'alice' };
    expect(isOwnProfile(ENTITY_TYPE_USER, 'alice', me)).toBe(true);
    expect(isOwnProfile(ENTITY_TYPE_USER, 'bob', me)).toBe(false);
    expect(getTaskCountParams({ isUserEntity: true, isCurrentUserProfile: true, fqn: 'alice' })).toEqual({
      view: 'visible',
    });
    expect(getTaskCountParams({ isUserEntity: true, isCurrentUserProfile: false, fqn: 'bob' })).toEqual({
      assignee: 'bob',
    });
    expect(getTaskCountParams({ isUserEntity: false, isCurrentUserProfile: false, fqn: 'svc.db.orders' })).toEqual({
      aboutEntity: 'svc.db.orders',
      view: 'entity',
    });

    const ownVisible = getTaskListRequest(
      {
        feedFilterType: FeedFilter.OWNER_OR_FOLLOWS,
        entityType: ENTITY_TYPE_USER,
        fqn: 'alice',
        currentUser: me,
        taskStatusGroup: TaskStatusGroup.Open,
      },
      { limit: 50 },
    );
    expect(ownVisible).toEqual({
      kind: 'visible',
      query: { statusGroup: TaskStatusGroup.Open, limit: 50, fields: ACTIVITY_FEED_TASK_LIST_FIELDS },
    });

    const other = getTaskListRequest(
      {
        feedFilterType: FeedFilter.OWNER_OR_FOLLOWS,
        entityType: ENTITY_TYPE_USER,
        fqn: 'bob',
        currentUser: me,
        taskStatusGroup: TaskStatusGroup.Open,
      },
      { limit: 50 },
    );
    expect(other).toEqual({
      kind: 'list',
      query: {
        statusGroup: TaskStatusGroup.Open,
        assignee: 'bob',
        createdBy: undefined,
        fields: ACTIVITY_FEED_TASK_LIST_FIELDS,
        limit: 50,
      },
    });
  });

  it('uses official Mentions feed filter on the mentions subtab', () => {
    expect(
      getActivityFeedFilter({
        isUserEntity: true,
        isAdminUser: false,
        currentUser: { name: 'alice' },
        fqn: 'alice',
        activeTab: 'mentions',
      }),
    ).toBe(FeedFilter.MENTIONS);
    expect(
      getActivityFeedFilter({
        isUserEntity: true,
        isAdminUser: false,
        currentUser: { name: 'alice' },
        fqn: 'alice',
        activeTab: 'tasks',
      }),
    ).toBe(FeedFilter.OWNER_OR_FOLLOWS);
  });
});
