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
import { orderBy } from 'lodash';
import { PagingResponse } from 'Models';
import { useCallback, useEffect, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../enums/entity.enum';
import { FeedFilter } from '../../../enums/mydata.enum';
import { Conversation } from '../../../generated/entity/feed/conversation';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useDomainStore } from '../../../hooks/useDomainStore';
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
import {
  getConversationsEntityLink,
  getConversationsFilterType,
  getConversationsUserId,
} from './ActivityFeedProvider.utils';

export const FEED_TASKS_QUERY_KEY = 'feedTasks';
export const FEED_CONVERSATIONS_QUERY_KEY = 'feedConversations';

const TASK_LIST_FIELDS = 'assignees,createdBy,about,comments,payload';

type FeedListPage<T> = PagingResponse<T[]>;
type FeedListData<T> = InfiniteData<FeedListPage<T>, string | undefined>;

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

interface FeedListOptions<T> {
  queryKey: QueryKey;
  fetchPage: (after?: string) => Promise<FeedListPage<T>>;
  enabled: boolean;
  errorMessage: string;
}

const useFeedList = <T>({
  queryKey,
  fetchPage,
  enabled,
  errorMessage,
}: FeedListOptions<T>): FeedList<T> => {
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
        return await fetchPage(pageParam);
      } catch (fetchError) {
        showErrorToast(fetchError as AxiosError, errorMessage);

        throw fetchError;
      }
    },
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.paging?.after,
    enabled,
    retry: false,
  });

  const items = useMemo(
    () => data?.pages.flatMap((page) => page.data) ?? [],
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

  return useFeedList<Task>({
    queryKey,
    fetchPage,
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
}

/** The conversations request an entity or user feed sends. */
export const getFeedConversationParams = ({
  filterType = FeedFilter.ALL,
  entityType,
  fqn,
  profileUserId,
  currentUserId,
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

  return useFeedList<Conversation>({
    queryKey,
    fetchPage,
    enabled,
    errorMessage: t('server.entity-fetch-error', { entity: entityLabel }),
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
