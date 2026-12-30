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
  useInfiniteQuery,
  useQueryClient,
} from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { last, orderBy, uniqBy } from 'lodash';
import { PagingResponse } from 'Models';
import { useCallback, useMemo } from 'react';
import { PAGE_SIZE_LARGE } from '../constants/constants';
import { TestCaseResolutionStatus } from '../generated/tests/testCaseResolutionStatus';
import { getListTestCaseIncidentByStateId } from '../rest/incidentManagerAPI';
import { Task, TaskEntityType } from '../rest/tasksAPI';
import { showErrorToast } from '../utils/ToastUtils';

export const INCIDENT_HISTORY_QUERY_KEY = 'incidentHistory';

type IncidentHistoryPage = PagingResponse<TestCaseResolutionStatus[]>;
type IncidentHistoryData = InfiniteData<
  IncidentHistoryPage,
  string | undefined
>;

/**
 * The resolution history an incident task shows. In task-first mode the task
 * id is the history's stateId (see IncidentTcrsSyncHandler); an older task
 * carries it in its payload.
 */
export const getIncidentStateId = (task?: Task) => {
  if (task?.type !== TaskEntityType.TestCaseResolution) {
    return undefined;
  }
  const payload = task.payload as
    | { testCaseResolutionStatusId?: string }
    | undefined;

  return payload?.testCaseResolutionStatusId ?? task.id;
};

const getQueryKey = (stateId?: string) => [INCIDENT_HISTORY_QUERY_KEY, stateId];

// A later copy of a record replaces an earlier one, so an update that repeats a
// status id shows the update.
const toTimeline = (statuses: TestCaseResolutionStatus[]) =>
  orderBy(
    uniqBy([...statuses].reverse(), 'id'),
    ['timestamp', 'id'],
    ['asc', 'asc']
  );

const withStatuses = (
  statuses: TestCaseResolutionStatus[],
  current?: IncidentHistoryData
): IncidentHistoryData => {
  const pages = current?.pages ?? [];
  const lastPage = last(pages);

  return {
    pages: [
      ...pages.slice(0, -1),
      {
        data: [...(lastPage?.data ?? []), ...statuses],
        paging: lastPage?.paging ?? { total: statuses.length },
      },
    ],
    pageParams: current?.pageParams ?? [undefined],
  };
};

/**
 * An incident's resolution steps, oldest first, read a page at a time.
 * `enabled: false` reads what another view loaded without fetching.
 */
export const useIncidentHistory = (stateId?: string, enabled = true) => {
  const queryClient = useQueryClient();
  const queryKey = useMemo(() => getQueryKey(stateId), [stateId]);

  const { data, hasNextPage, isFetchingNextPage, fetchNextPage } =
    useInfiniteQuery({
      queryKey,
      queryFn: async ({ pageParam }) => {
        try {
          return await getListTestCaseIncidentByStateId(stateId ?? '', {
            limit: PAGE_SIZE_LARGE,
            after: pageParam,
          });
        } catch (error) {
          showErrorToast(error as AxiosError);

          throw error;
        }
      },
      initialPageParam: undefined as string | undefined,
      getNextPageParam: (page) => page.paging?.after,
      enabled: enabled && Boolean(stateId),
      retry: false,
    });

  const statuses = useMemo(
    () => toTimeline(data?.pages.flatMap((page) => page.data) ?? []),
    [data]
  );

  const loadMore = useCallback(() => {
    void fetchNextPage();
  }, [fetchNextPage]);

  const addStatuses = useCallback(
    (added: TestCaseResolutionStatus[]) => {
      if (stateId) {
        queryClient.setQueryData<IncidentHistoryData>(queryKey, (current) =>
          withStatuses(added, current)
        );
      }
    },
    [queryClient, queryKey, stateId]
  );

  return {
    statuses,
    hasMore: Boolean(hasNextPage),
    isLoadingMore: isFetchingNextPage,
    loadMore,
    addStatuses,
  };
};
