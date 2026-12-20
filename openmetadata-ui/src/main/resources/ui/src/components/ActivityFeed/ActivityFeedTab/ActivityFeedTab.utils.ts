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

import { AxiosError } from 'axios';
import { isEmpty, max, minBy } from 'lodash';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import { Conversation } from '../../../generated/entity/feed/conversation';
import { Task } from '../../../rest/tasksAPI';

// Only a failed load that left nothing listed replaces the list: a failed
// later page keeps the loaded rows (the provider toasts the failure).
export const isListLoadFailed = (
  error: AxiosError | undefined,
  loading: boolean,
  hasRows: boolean
) => Boolean(error) && !loading && !hasRows;

// The time a conversation is listed and paged by.
export const getConversationTimestamp = (feed: Conversation): number =>
  feed.updatedAt ?? feed.createdAt ?? 0;

const getActivityTimestamp = (event: ActivityEvent): number =>
  event.timestamp ?? 0;

interface PagedFeedList<T> {
  items: T[];
  hasMore: boolean;
}

const oldestIfMore = <T>(
  { items, hasMore }: PagedFeedList<T>,
  getTimestamp: (item: T) => number
) => {
  const oldest = minBy(items, getTimestamp);

  return hasMore && oldest ? getTimestamp(oldest) : undefined;
};

// A list with more extends the merged list when it sets the cut or has no rows yet.
const isExtending = <T>(
  { items, hasMore }: PagedFeedList<T>,
  edge: number | undefined,
  cutAt: number | undefined
) => hasMore && (isEmpty(items) || edge === cutAt);

/**
 * The activity events and conversations the All list shows together. Each is
 * read a page at a time, so below the oldest item of a list that has more, that
 * list may still hold items: the merged list stops at the newest such point, and
 * "Load more" extends only the lists that set it.
 */
export const cutMergedFeed = (
  activity: PagedFeedList<ActivityEvent>,
  conversations: PagedFeedList<Conversation>
) => {
  const activityEdge = oldestIfMore(activity, getActivityTimestamp);
  const conversationEdge = oldestIfMore(
    conversations,
    getConversationTimestamp
  );
  const cutAt = max([activityEdge, conversationEdge]);
  const isShown = (timestamp: number) =>
    cutAt === undefined || timestamp >= cutAt;

  return {
    activity: activity.items.filter((event) =>
      isShown(getActivityTimestamp(event))
    ),
    conversations: conversations.items.filter((feed) =>
      isShown(getConversationTimestamp(feed))
    ),
    extendsActivity: isExtending(activity, activityEdge, cutAt),
    extendsConversations: isExtending(conversations, conversationEdge, cutAt),
  };
};

// A task deep link only opens inside the page of the asset the task is about.
export const isTaskAboutEntity = (
  task: Pick<Task, 'about'>,
  entityType: string,
  fqn: string
) => task.about?.type === entityType && task.about?.fullyQualifiedName === fqn;
