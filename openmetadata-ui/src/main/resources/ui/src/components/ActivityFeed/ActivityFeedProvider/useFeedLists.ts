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
import {
  InfiniteData,
  QueryClient,
  QueryKey,
  useInfiniteQuery,
  useQueryClient,
} from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { minBy, orderBy, uniqBy } from 'lodash';
import { PagingResponse } from 'Models';
import { useCallback, useEffect, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { DEFAULT_DOMAIN_VALUE } from '../../../constants/constants';
import { EntityType } from '../../../enums/entity.enum';
import { FeedFilter } from '../../../enums/mydata.enum';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import { Conversation } from '../../../generated/entity/feed/conversation';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useDomainStore } from '../../../hooks/useDomainStore';
import {
  getEntityActivityByFqn,
  getUserActivity,
} from '../../../rest/activityAPI';
import {
  listConversations,
  ListConversationsParams,
} from '../../../rest/conversationsAPI';
import {
  listMyAssignedTasks,
  listMyCreatedTasks,
  listMyVisibleTasks,
  listTasks,
  Task,
  TaskStatusGroup,
} from '../../../rest/tasksAPI';
import { showErrorToast } from '../../../utils/ToastUtils';
import { getActivityLookbackDays } from '../../discovery/personal-space/InboxPage/inbox.utils';
import {
  getConversationsEntityLink,
  getConversationsFilterType,
  getConversationsUserId,
} from './ActivityFeedProvider.utils';

export const FEED_TASKS_QUERY_KEY = 'feedTasks';
export const FEED_CONVERSATIONS_QUERY_KEY = 'feedConversations';
export const FEED_ACTIVITY_QUERY_KEY = 'feedActivity';
export const ACTIVITY_PAGE_SIZE = 50;

export const TASK_LIST_FIELDS = 'assignees,createdBy,about,comments,payload';

type FeedListItem = { id?: string };
type FeedListPage<T> = PagingResponse<T[]>;
type FeedListData<T> = InfiniteData<FeedListPage<T>, unknown>;

type TaskListUser = { fullyQualifiedName?: string; name?: string } | undefined;

interface TaskListScope {
  feedFilterType: FeedFilter;
  entityType?: EntityType;
  fqn?: string;
  currentUser: TaskListUser;
  taskStatusGroup?: TaskStatusGroup;
}

/** The "my tasks" endpoints differ only by which side of the task the filter names. */
const myTasksEndpointFor = (feedFilterType: FeedFilter) => {
  if (feedFilterType === FeedFilter.ASSIGNED_BY) {
    return listMyCreatedTasks;
  }

  return feedFilterType === FeedFilter.ASSIGNED_TO
    ? listMyAssignedTasks
    : listMyVisibleTasks;
};

/** True when the profile being viewed is the logged-in user's own. */
const isOwnProfile = ({ entityType, fqn, currentUser }: TaskListScope) =>
  entityType === EntityType.USER &&
  Boolean(fqn) &&
  [currentUser?.fullyQualifiedName, currentUser?.name].includes(fqn);

const mentionedTaskParams = ({
  entityType,
  fqn,
  currentUser,
}: TaskListScope) => ({
  mentionedUser: currentUser?.fullyQualifiedName ?? currentUser?.name,
  // Scope to the entity only on an entity page; a user page wants every mention.
  aboutEntity: entityType !== EntityType.USER && fqn ? fqn : undefined,
});

const otherUserTaskParams = ({
  feedFilterType,
  fqn,
  currentUser,
  taskStatusGroup,
}: TaskListScope) => {
  const assigneeFqn =
    fqn || currentUser?.fullyQualifiedName || currentUser?.name;
  const isCreatedByFilter = feedFilterType === FeedFilter.ASSIGNED_BY;

  return {
    statusGroup: taskStatusGroup,
    assignee: isCreatedByFilter ? undefined : assigneeFqn,
    createdBy: isCreatedByFilter ? assigneeFqn : undefined,
  };
};

/** Picks the task endpoint the current scope calls for. */
const fetchTaskList = (
  scope: TaskListScope,
  after?: string
): Promise<FeedListPage<Task>> => {
  const common = { after, fields: TASK_LIST_FIELDS };
  const { feedFilterType, entityType, fqn, taskStatusGroup } = scope;
  const scoped = { statusGroup: taskStatusGroup, ...common };

  if (feedFilterType === FeedFilter.MENTIONS) {
    // `scoped`, not `common`: mentioned tasks are status-filtered like every
    // other branch. mentionedTaskParams never sets statusGroup, so no collision.
    return listTasks({ ...mentionedTaskParams(scope), ...scoped });
  }

  if (isOwnProfile(scope)) {
    return myTasksEndpointFor(feedFilterType)(scoped);
  }

  if (entityType === EntityType.USER) {
    return listTasks({ ...otherUserTaskParams(scope), ...common });
  }

  if (entityType && fqn) {
    return listTasks({ aboutEntity: fqn, ...scoped });
  }

  return myTasksEndpointFor(feedFilterType)(scoped);
};

export interface FeedList<T> {
  items: T[];
  // The first page is loading, so an empty list is not an empty result.
  isLoading: boolean;
  isFetchingMore: boolean;
  // Either of the above.
  isBusy: boolean;
  // The last read failed, so an empty list is not an empty result either.
  error?: AxiosError;
  hasMore: boolean;
  loadMore: () => void;
  refetch: () => void;
  // Puts a new item at the top of this list.
  prepend: (item: T) => void;
}

interface FeedListOptions<T, P, Page extends FeedListPage<T>> {
  queryKey: QueryKey;
  fetchPage: (pageParam?: P) => Promise<Page>;
  getNextPageParam: (page: Page, pageParam?: P) => P | undefined;
  enabled: boolean;
  errorMessage: string;
}

const getAfterCursor = <T>(page: FeedListPage<T>) => page.paging?.after;

const useFeedList = <
  T extends FeedListItem,
  P,
  Page extends FeedListPage<T> = FeedListPage<T>
>({
  queryKey,
  fetchPage,
  getNextPageParam,
  enabled,
  errorMessage,
}: FeedListOptions<T, P, Page>): FeedList<T> => {
  const queryClient = useQueryClient();
  const {
    data,
    error,
    isLoading,
    isFetchingNextPage,
    hasNextPage,
    fetchNextPage,
    refetch,
  } = useInfiniteQuery({
    queryKey,
    queryFn: async ({ pageParam }) => {
      try {
        return await fetchPage(pageParam as P | undefined);
      } catch (fetchError) {
        showErrorToast(fetchError as AxiosError, errorMessage);

        throw fetchError;
      }
    },
    initialPageParam: undefined as P | undefined,
    getNextPageParam: (page, _pages, pageParam) =>
      getNextPageParam(page, pageParam as P | undefined),
    enabled,
    retry: false,
  });

  const items = useMemo(
    // A page read by time can repeat the previous page's last items.
    () => uniqBy(data?.pages.flatMap((page) => page.data) ?? [], 'id'),
    [data]
  );

  const loadMore = useCallback(() => {
    void fetchNextPage();
  }, [fetchNextPage]);

  const refetchList = useCallback(() => {
    void refetch();
  }, [refetch]);

  const prepend = useCallback(
    (item: T) =>
      queryClient.setQueryData<FeedListData<T>>(queryKey, (current) =>
        current
          ? {
              ...current,
              pages: current.pages.map((page, index) =>
                index === 0 ? { ...page, data: [item, ...page.data] } : page
              ),
            }
          : current
      ),
    [queryClient, queryKey]
  );

  return {
    items,
    isLoading,
    isFetchingMore: isFetchingNextPage,
    isBusy: isLoading || isFetchingNextPage,
    error: (error as AxiosError | null) ?? undefined,
    hasMore: Boolean(hasNextPage),
    loadMore,
    refetch: refetchList,
    prepend,
  };
};

export interface FeedTaskListScope {
  filterType?: FeedFilter;
  entityType?: EntityType;
  fqn?: string;
  taskStatusGroup?: TaskStatusGroup;
  enabled?: boolean;
}

/**
 * The tasks a feed lists, newest first within each page. The withDomainFilter
 * interceptor scopes the request to the picked domain, so the domain is part of
 * the key.
 */
export const useFeedTasks = ({
  filterType = FeedFilter.ALL,
  entityType,
  fqn,
  taskStatusGroup,
  enabled = true,
}: FeedTaskListScope): FeedList<Task> => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const activeDomain = useDomainStore((state) => state.activeDomain);
  const userName = currentUser?.fullyQualifiedName ?? currentUser?.name;

  const queryKey = useMemo(
    () => [
      FEED_TASKS_QUERY_KEY,
      { filterType, entityType, fqn, taskStatusGroup, userName, activeDomain },
    ],
    [filterType, entityType, fqn, taskStatusGroup, userName, activeDomain]
  );

  const fetchPage = useCallback(
    async (after?: string) => {
      const page = await fetchTaskList(
        {
          feedFilterType: filterType,
          entityType,
          fqn,
          currentUser,
          taskStatusGroup,
        },
        after
      );

      return { ...page, data: orderBy(page.data, ['createdAt'], ['desc']) };
    },
    [filterType, entityType, fqn, currentUser, taskStatusGroup]
  );

  return useFeedList<Task, string>({
    queryKey,
    fetchPage,
    getNextPageParam: getAfterCursor,
    // A list about one entity waits for its fqn.
    enabled: enabled && (!entityType || Boolean(fqn)),
    errorMessage: t('server.entity-fetch-error', {
      entity: t('label.task-plural'),
    }),
  });
};

interface FeedConversationScope {
  filterType?: FeedFilter;
  entityType?: EntityType;
  fqn?: string;
  // The user whose profile is open, on a user page.
  profileUserId?: string;
  currentUserId?: string;
  // The window's start: conversations updated since then.
  startTs?: number;
}

/** The conversations request an entity or user feed sends. */
export const getFeedConversationParams = ({
  filterType = FeedFilter.ALL,
  entityType,
  fqn,
  profileUserId,
  currentUserId,
  startTs,
}: FeedConversationScope): ListConversationsParams => {
  const userId = getConversationsUserId(
    entityType,
    filterType,
    profileUserId,
    currentUserId
  );

  return {
    entityLink: getConversationsEntityLink(entityType, fqn),
    includeFields: true,
    filterType: getConversationsFilterType(filterType, userId),
    userId,
    startTs,
  };
};

/** The conversations a feed lists, read a page at a time. */
export const useFeedConversations = (
  params: ListConversationsParams,
  { enabled = true, entityLabel }: { enabled?: boolean; entityLabel: string }
): FeedList<Conversation> => {
  const { t } = useTranslation();
  const activeDomain = useDomainStore((state) => state.activeDomain);

  const queryKey = useMemo(
    () => [FEED_CONVERSATIONS_QUERY_KEY, params, activeDomain],
    [params, activeDomain]
  );

  const fetchPage = useCallback(
    (after?: string) => listConversations({ ...params, after }),
    [params]
  );

  return useFeedList<Conversation, string>({
    queryKey,
    fetchPage,
    getNextPageParam: getAfterCursor,
    enabled,
    errorMessage: t('server.entity-fetch-error', { entity: entityLabel }),
  });
};

export type ActivityListPage = FeedListPage<ActivityEvent> & {
  // Nothing older is left in the window.
  isLast: boolean;
};

/**
 * The page before the oldest event read. `endTs` is exclusive, so the next page
 * starts one millisecond above it and repeats the events sharing that
 * millisecond; the list drops them by id.
 */
export const getNextActivityEndTs = (
  page: ActivityListPage,
  lastEndTs?: number
): number | undefined => {
  const oldest = minBy(page.data, 'timestamp')?.timestamp;
  if (page.isLast || oldest === undefined) {
    return undefined;
  }
  const next = oldest + 1;

  // ponytail: a full page within one millisecond cannot move past it, so the
  // rest of that millisecond is skipped; a cursor would keep it.
  return lastEndTs === undefined || next < lastEndTs ? next : oldest;
};

export interface FeedActivityScope {
  entityType?: EntityType;
  fqn?: string;
  // The user whose activity a user page lists.
  userId?: string;
  // The window's start; it runs to now.
  startTs: number;
  enabled?: boolean;
}

/**
 * An entity's or a user's activity events in the window, newest first, a page
 * at a time. A user's activity follows the picked domain; an asset's own
 * activity is not narrowed by it, like its tasks.
 */
export const useFeedActivity = ({
  entityType,
  fqn,
  userId,
  startTs,
  enabled = true,
}: FeedActivityScope): FeedList<ActivityEvent> => {
  const { t } = useTranslation();
  const activeDomain = useDomainStore((state) => state.activeDomain);
  const isUser = entityType === EntityType.USER;
  const domain =
    isUser && activeDomain !== DEFAULT_DOMAIN_VALUE ? activeDomain : undefined;

  const queryKey = useMemo(
    () => [
      FEED_ACTIVITY_QUERY_KEY,
      { entityType, fqn, userId, startTs, domain },
    ],
    [entityType, fqn, userId, startTs, domain]
  );

  const fetchPage = useCallback(
    async (endTs?: number) => {
      const params = {
        days: getActivityLookbackDays(startTs),
        limit: ACTIVITY_PAGE_SIZE,
        endTs,
      };
      const page = isUser
        ? await getUserActivity(userId ?? '', { ...params, domain })
        : await getEntityActivityByFqn(entityType ?? '', fqn ?? '', params);
      // `days` rounds up to whole days; the window starts at startTs.
      const data = page.data.filter(
        (event) => (event.timestamp ?? 0) >= startTs
      );
      // A user's activity drops the events the viewer cannot see after the
      // page is read, so only an empty page shows it has ended.
      const isServerEnd = isUser
        ? page.data.length === 0
        : page.data.length < ACTIVITY_PAGE_SIZE;

      return {
        ...page,
        data,
        isLast: isServerEnd || data.length < page.data.length,
      };
    },
    [isUser, userId, domain, entityType, fqn, startTs]
  );

  return useFeedList<ActivityEvent, number, ActivityListPage>({
    queryKey,
    fetchPage,
    getNextPageParam: getNextActivityEndTs,
    enabled: enabled && Boolean(isUser ? userId : entityType && fqn),
    errorMessage: t('server.entity-fetch-error', {
      entity: t('label.activity'),
    }),
  });
};

const updateCachedItems = <T>(
  queryClient: QueryClient,
  key: string,
  update: (items: T[]) => T[]
) =>
  queryClient.setQueriesData<FeedListData<T>>({ queryKey: [key] }, (data) =>
    data
      ? {
          ...data,
          pages: data.pages.map((page) => ({
            ...page,
            data: update(page.data),
          })),
        }
      : data
  );

/** Applies a change to every cached feed task list. */
export const updateCachedTasks = (
  queryClient: QueryClient,
  update: (tasks: Task[]) => Task[]
) => updateCachedItems(queryClient, FEED_TASKS_QUERY_KEY, update);

/** Applies a change to every cached feed activity list. */
export const updateCachedActivity = (
  queryClient: QueryClient,
  update: (events: ActivityEvent[]) => ActivityEvent[]
) => updateCachedItems(queryClient, FEED_ACTIVITY_QUERY_KEY, update);

/** Applies a change to every cached feed conversation list. */
export const updateCachedConversations = (
  queryClient: QueryClient,
  update: (conversations: Conversation[]) => Conversation[]
) => updateCachedItems(queryClient, FEED_CONVERSATIONS_QUERY_KEY, update);

/** Reads a list's next page once its end scrolls into view. */
export const useLoadMoreWhenInView = (
  {
    error,
    hasMore,
    isBusy,
    loadMore,
  }: Pick<FeedList<unknown>, 'error' | 'hasMore' | 'isBusy' | 'loadMore'>,
  isInView: boolean
) => {
  useEffect(() => {
    if (isInView && hasMore && !isBusy && !error) {
      loadMore();
    }
  }, [error, hasMore, isBusy, isInView, loadMore]);
};
