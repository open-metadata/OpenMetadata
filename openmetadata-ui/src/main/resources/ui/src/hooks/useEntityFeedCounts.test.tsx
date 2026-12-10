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
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import { ReactNode } from 'react';
import { EntityType } from '../enums/entity.enum';
import { getEntityActivityByFqn } from '../rest/activityAPI';
import { listConversations } from '../rest/conversationsAPI';
import { getTaskCounts } from '../rest/tasksAPI';
import { showErrorToast } from '../utils/ToastUtils';
import { useEntityFeedCounts } from './useEntityFeedCounts';

jest.mock('../rest/activityAPI', () => ({
  getEntityActivityByFqn: jest.fn(),
}));

jest.mock('../rest/conversationsAPI', () => ({
  listConversations: jest.fn(),
}));

jest.mock('../rest/tasksAPI', () => ({
  getTaskCounts: jest.fn(),
}));

jest.mock('../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const mockTaskCounts = getTaskCounts as jest.Mock;
const mockActivity = getEntityActivityByFqn as jest.Mock;
const mockConversations = listConversations as jest.Mock;

const FQN = 'svc.db.schema.orders';

const renderCounts = (
  fqn: string | undefined,
  options?: Parameters<typeof useEntityFeedCounts>[2]
) => {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );

  return renderHook(() => useEntityFeedCounts(EntityType.TABLE, fqn, options), {
    wrapper,
  });
};

describe('useEntityFeedCounts', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockTaskCounts.mockResolvedValue({ total: 5, open: 2, completed: 3 });
    mockActivity.mockResolvedValue({ data: [], paging: { total: 4 } });
    mockConversations.mockResolvedValue({ data: [], paging: { total: 1 } });
  });

  it('counts tasks, activity and conversations about the entity', async () => {
    const { result } = renderCounts(FQN);

    await waitFor(() => expect(result.current.feedCount.totalCount).toBe(7));

    expect(result.current.feedCount).toEqual({
      openTaskCount: 2,
      closedTaskCount: 3,
      totalTasksCount: 5,
      activityCount: 4,
      conversationCount: 1,
      mentionCount: 0,
      totalCount: 7,
    });
    expect(mockTaskCounts).toHaveBeenCalledWith({ aboutEntity: FQN });
    expect(mockActivity).toHaveBeenCalledWith(EntityType.TABLE, FQN, {
      days: 30,
      limit: 0,
    });
    expect(mockConversations).toHaveBeenCalledWith({
      entityLink: `<#E::table::${FQN}>`,
      includeFields: true,
      limit: 1,
    });
  });

  it.each([
    ['the page cannot read the entity yet', FQN, { enabled: false }],
    ['there is no fqn', undefined, undefined],
  ])('sends nothing while %s', async (_, fqn, options) => {
    const { result } = renderCounts(fqn, options);

    await act(() => result.current.getEntityFeedCount());

    expect(mockTaskCounts).not.toHaveBeenCalled();
    expect(mockActivity).not.toHaveBeenCalled();
    expect(result.current.feedCount.totalCount).toBe(0);
  });

  it('loads and reloads only the task counts without includeActivity', async () => {
    const { result } = renderCounts(FQN, { includeActivity: false });

    await waitFor(() => expect(result.current.feedCount.openTaskCount).toBe(2));
    await act(() => result.current.getEntityFeedCount());

    expect(mockTaskCounts).toHaveBeenCalledTimes(2);
    expect(mockActivity).not.toHaveBeenCalled();
    expect(mockConversations).not.toHaveBeenCalled();
    expect(result.current.feedCount.totalCount).toBe(2);
  });

  it('keeps the task counts and shows an error when the activity count fails', async () => {
    const error = new Error('activity unavailable');
    mockActivity.mockRejectedValue(error);

    const { result } = renderCounts(FQN);

    await waitFor(() =>
      expect(showErrorToast).toHaveBeenCalledWith(
        error,
        'server.entity-feed-fetch-error'
      )
    );

    expect(result.current.feedCount.openTaskCount).toBe(2);
    expect(result.current.feedCount.activityCount).toBe(0);
  });

  it('reloads every count through getEntityFeedCount', async () => {
    const { result } = renderCounts(FQN);

    await waitFor(() => expect(result.current.feedCount.totalCount).toBe(7));
    mockTaskCounts.mockResolvedValue({ total: 6, open: 3, completed: 3 });
    mockConversations.mockResolvedValue({ data: [], paging: { total: 2 } });
    await act(() => result.current.getEntityFeedCount());

    await waitFor(() => expect(result.current.feedCount.totalCount).toBe(9));
  });

  it('replaces the counts with the ones passed to handleFeedCount', async () => {
    const { result } = renderCounts(FQN);

    await waitFor(() => expect(result.current.feedCount.totalCount).toBe(7));
    act(() =>
      result.current.handleFeedCount({
        openTaskCount: 1,
        closedTaskCount: 0,
        totalTasksCount: 1,
        activityCount: 0,
        conversationCount: 3,
        mentionCount: 0,
        totalCount: 4,
      })
    );

    await waitFor(() =>
      expect(result.current.feedCount).toEqual({
        openTaskCount: 1,
        closedTaskCount: 0,
        totalTasksCount: 1,
        activityCount: 0,
        conversationCount: 3,
        mentionCount: 0,
        totalCount: 4,
      })
    );
  });
});
