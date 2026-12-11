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
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../enums/entity.enum';
import { FeedFilter } from '../../../enums/mydata.enum';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import { Conversation } from '../../../generated/entity/feed/conversation';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { Task, TaskStatusGroup } from '../../../rest/tasksAPI';
import {
  ACTIVITY_PAGE_SIZE,
  FeedList,
  getFeedConversationParams,
  useFeedActivity,
  useFeedConversations,
  useFeedTasks,
} from '../ActivityFeedProvider/useFeedLists';
import { cutMergedFeed } from './ActivityFeedTab.utils';

interface ActivityFeedTabListScope {
  isTaskTab: boolean;
  isAllTab: boolean;
  filterType?: FeedFilter;
  entityType: EntityType;
  fqn: string;
  taskStatusGroup: TaskStatusGroup;
  // The user whose profile is open, on a user page.
  profileUserId?: string;
  // The Activity window's start; Tasks have no window.
  startTs: number;
}

type ListStatus = Omit<FeedList<unknown>, 'items' | 'prepend'>;

/** The All sub-tab's two lists read as one; "Load more" extends `extending`. */
const combineLists = (
  lists: ListStatus[],
  extending: ListStatus[]
): ListStatus => ({
  isLoading: lists.some((list) => list.isLoading),
  isFetchingMore: lists.some((list) => list.isFetchingMore),
  isBusy: lists.some((list) => list.isBusy),
  error: lists.find((list) => list.error)?.error,
  hasMore: lists.some((list) => list.hasMore),
  loadMore: () => extending.forEach((list) => !list.isBusy && list.loadMore()),
  refetch: () => lists.forEach((list) => list.refetch()),
});

export interface ActivityFeedTabLists {
  taskList: FeedList<Task>;
  conversationList: FeedList<Conversation>;
  // What the active sub-tab shows; All cuts its merged lists where both are whole.
  tasks: Task[];
  conversations: Conversation[];
  activityEvents: ActivityEvent[];
  activeList: ListStatus;
}

/**
 * The Activity tab's lists. Only those its sub-tab shows are read: Tasks reads
 * the tasks, Mentions the conversations, and All the conversations and the
 * activity events in the window.
 */
export const useActivityFeedTabLists = ({
  isTaskTab,
  isAllTab,
  filterType,
  entityType,
  fqn,
  taskStatusGroup,
  profileUserId,
  startTs,
}: ActivityFeedTabListScope): ActivityFeedTabLists => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const hasEntity = Boolean(fqn);

  const conversationParams = useMemo(
    () => ({
      ...getFeedConversationParams({
        filterType,
        entityType,
        fqn,
        profileUserId,
        currentUserId: currentUser?.id,
        startTs,
      }),
      limit: ACTIVITY_PAGE_SIZE,
    }),
    [filterType, entityType, fqn, profileUserId, currentUser?.id, startTs]
  );

  const taskList = useFeedTasks({
    filterType,
    entityType,
    fqn,
    taskStatusGroup,
    enabled: hasEntity && isTaskTab,
  });
  const conversationList = useFeedConversations(conversationParams, {
    enabled: hasEntity && !isTaskTab,
    entityLabel: t('label.activity-feed'),
  });
  const activityList = useFeedActivity({
    entityType,
    fqn,
    userId: profileUserId,
    startTs,
    enabled: hasEntity && isAllTab,
  });

  const { items: events, hasMore: hasMoreEvents } = activityList;
  const { items: conversationItems, hasMore: hasMoreConversations } =
    conversationList;
  const merged = useMemo(
    () =>
      isAllTab
        ? cutMergedFeed(
            { items: events, hasMore: hasMoreEvents },
            { items: conversationItems, hasMore: hasMoreConversations }
          )
        : {
            activity: [],
            conversations: conversationItems,
            extendsActivity: false,
            extendsConversations: false,
          },
    [isAllTab, events, hasMoreEvents, conversationItems, hasMoreConversations]
  );

  const getActiveList = (): ListStatus => {
    if (isTaskTab) {
      return taskList;
    }

    return isAllTab
      ? combineLists(
          [activityList, conversationList],
          [
            ...(merged.extendsActivity ? [activityList] : []),
            ...(merged.extendsConversations ? [conversationList] : []),
          ]
        )
      : conversationList;
  };

  return {
    taskList,
    conversationList,
    tasks: taskList.items,
    conversations: merged.conversations,
    activityEvents: merged.activity,
    activeList: getActiveList(),
  };
};
