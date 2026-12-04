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
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { useCallback, useEffect, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../enums/entity.enum';
import { FeedCounts } from '../interface/feed.interface';
import {
  buildFeedCounts,
  fetchEntityActivityCounts,
  fetchEntityTaskCounts,
} from '../utils/FeedUtilsPure';
import { showErrorToast } from '../utils/ToastUtils';

export const ENTITY_FEED_COUNTS_QUERY_KEY = ['entityFeedCounts'];

const NO_TASKS = { openTaskCount: 0, closedTaskCount: 0, totalTasksCount: 0 };
const NO_ACTIVITY = { conversationCount: 0, activityCount: 0 };

interface UseEntityFeedCountsOptions {
  /** False until the page may read the entity. */
  enabled?: boolean;
  /** False when the page shows only the task counts. */
  includeActivity?: boolean;
}

/**
 * The feed and task counts of an entity page. Tasks and activity are separate
 * queries, so one failing request leaves the other count in place.
 * `getEntityFeedCount` reloads them and `handleFeedCount` replaces them.
 */
export const useEntityFeedCounts = (
  entityType: EntityType,
  fqn: string | undefined,
  { enabled = true, includeActivity = true }: UseEntityFeedCountsOptions = {}
) => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const isEnabled = enabled && Boolean(fqn);
  const isActivityEnabled = isEnabled && includeActivity;
  const tasksKey = useMemo(
    () => [...ENTITY_FEED_COUNTS_QUERY_KEY, 'tasks', fqn],
    [fqn]
  );
  const activityKey = useMemo(
    () => [...ENTITY_FEED_COUNTS_QUERY_KEY, 'activity', entityType, fqn],
    [entityType, fqn]
  );

  const tasks = useQuery({
    queryKey: tasksKey,
    queryFn: () => fetchEntityTaskCounts(fqn ?? ''),
    enabled: isEnabled,
  });
  const activity = useQuery({
    queryKey: activityKey,
    queryFn: () => fetchEntityActivityCounts(entityType, fqn ?? ''),
    enabled: isActivityEnabled,
  });

  const error = tasks.error ?? activity.error;

  useEffect(() => {
    if (error) {
      showErrorToast(error as AxiosError, t('server.entity-feed-fetch-error'));
    }
  }, [error, t]);

  const feedCount = useMemo(
    () => buildFeedCounts(tasks.data ?? NO_TASKS, activity.data ?? NO_ACTIVITY),
    [tasks.data, activity.data]
  );

  const { refetch: refetchTasks } = tasks;
  const { refetch: refetchActivity } = activity;

  const getEntityFeedCount = useCallback(async () => {
    await Promise.all([
      isEnabled && refetchTasks(),
      isActivityEnabled && refetchActivity(),
    ]);
  }, [isEnabled, isActivityEnabled, refetchTasks, refetchActivity]);

  const handleFeedCount = useCallback(
    ({
      openTaskCount,
      closedTaskCount,
      totalTasksCount,
      conversationCount,
      activityCount,
    }: FeedCounts) => {
      queryClient.setQueryData(tasksKey, {
        openTaskCount,
        closedTaskCount,
        totalTasksCount,
      });
      queryClient.setQueryData(activityKey, {
        conversationCount,
        activityCount,
      });
    },
    [queryClient, tasksKey, activityKey]
  );

  return { feedCount, getEntityFeedCount, handleFeedCount };
};
