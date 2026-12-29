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
import { useCallback, useMemo } from 'react';
import { BatchApprovalSummary } from '../../../../generated/api/tasks/batchApprovalSummary';
import { DecideBatchItems } from '../../../../generated/api/tasks/decideBatchItems';
import { BatchApprovalItem } from '../../../../generated/entity/tasks/batchApprovalItem';
import {
  decideBatchApprovalItems,
  getBatchApprovalItems,
  getBatchApprovalSummary,
} from '../../../../rest/tasksAPI';
import { showErrorToast } from '../../../../utils/ToastUtils';
import {
  BatchApprovalStatusFilter,
  BATCH_APPROVAL_ALL_STATUSES,
  BATCH_APPROVAL_COLLECTING_POLL_MS,
  BATCH_APPROVAL_ITEMS_QUERY_KEY,
  BATCH_APPROVAL_PAGE_SIZE,
  BATCH_APPROVAL_SUMMARY_QUERY_KEY,
} from './components/BatchApprovalItems.constants';

export interface BatchApprovalItemsQuery {
  status: BatchApprovalStatusFilter;
  search: string;
  page: number;
}

export interface UseBatchApprovalItemsResult {
  summary?: BatchApprovalSummary;
  isSummaryLoading: boolean;
  items: BatchApprovalItem[];
  /** Undefined until the first page has loaded. */
  total?: number;
  isItemsLoading: boolean;
  /** Resolves with the updated summary, or undefined when the server refused. */
  decide: (body: DecideBatchItems) => Promise<BatchApprovalSummary | undefined>;
}

/**
 * A batch approval task's summary and one page of its items, and the decide
 * call that refreshes both. While the run is still adding items both are
 * re-read on an interval, so the panel opens for decisions on its own.
 */
export const useBatchApprovalItems = (
  taskId: string,
  { status, search, page }: BatchApprovalItemsQuery
): UseBatchApprovalItemsResult => {
  const queryClient = useQueryClient();
  const summaryKey = useMemo(
    () => [BATCH_APPROVAL_SUMMARY_QUERY_KEY, taskId],
    [taskId]
  );

  const { data: summary, isLoading: isSummaryLoading } = useQuery({
    queryKey: summaryKey,
    queryFn: ({ signal }) => getBatchApprovalSummary(taskId, signal),
    refetchInterval: (query) =>
      query.state.data?.collecting ? BATCH_APPROVAL_COLLECTING_POLL_MS : false,
  });
  const isCollecting = Boolean(summary?.collecting);

  const { data: itemsPage, isLoading: isItemsLoading } = useQuery({
    // Keyed on `isCollecting` too, so the list is re-read the moment the run
    // has added its last item rather than on the next poll.
    queryKey: [
      BATCH_APPROVAL_ITEMS_QUERY_KEY,
      taskId,
      status,
      search,
      page,
      isCollecting,
    ],
    queryFn: ({ signal }) =>
      getBatchApprovalItems(
        taskId,
        {
          status: status === BATCH_APPROVAL_ALL_STATUSES ? undefined : status,
          q: search || undefined,
          limit: BATCH_APPROVAL_PAGE_SIZE,
          offset: (page - 1) * BATCH_APPROVAL_PAGE_SIZE,
        },
        signal
      ),
    refetchInterval: isCollecting ? BATCH_APPROVAL_COLLECTING_POLL_MS : false,
  });

  const items = useMemo(() => itemsPage?.data ?? [], [itemsPage]);

  const decide = useCallback(
    async (body: DecideBatchItems) => {
      let updated: BatchApprovalSummary | undefined;
      try {
        updated = await decideBatchApprovalItems(taskId, body);
        queryClient.setQueryData(summaryKey, updated);
      } catch (error) {
        // A refused decision (409 while the run still adds items, 403 for
        // items the viewer may not decide) means this view is out of date.
        showErrorToast(error as AxiosError);
        void queryClient.invalidateQueries({ queryKey: summaryKey });
      } finally {
        void queryClient.invalidateQueries({
          queryKey: [BATCH_APPROVAL_ITEMS_QUERY_KEY, taskId],
        });
      }

      return updated;
    },
    [queryClient, summaryKey, taskId]
  );

  return {
    summary,
    isSummaryLoading,
    items,
    total: itemsPage?.paging.total,
    isItemsLoading,
    decide,
  };
};
