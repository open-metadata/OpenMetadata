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
import { DEFAULT_DOMAIN_VALUE } from '../../../../constants/constants';
import {
  IncidentGroupBy,
  TestCaseIncidentGroup,
} from '../../../../generated/tests/testCaseIncidentGroup';
import { useDomainStore } from '../../../../hooks/useDomainStore';
import { getListTestCaseIncidentStatus } from '../../../../rest/incidentManagerAPI';
import { runQueryNotificationsSynchronously } from '../../../../test/unit/test-utils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { IncidentGroupFilters } from './IncidentGroups.types';
import { useIncidentGroupIncidents } from './useIncidentGroupIncidents';

const mockList = getListTestCaseIncidentStatus as jest.Mock;

jest.mock('../../../../rest/incidentManagerAPI', () => ({
  getListTestCaseIncidentStatus: jest.fn(),
}));

// Small pages keep the paging cases short; the real hook reads the user's saved list size.
jest.mock('../../../../hooks/paging/useSavedPageSize', () => ({
  useSavedPageSize: () => ({
    savedPageSize: 4,
    savePageSize: jest.fn(),
    resolvePageSize: jest.fn(),
  }),
}));

jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const FILTERS: IncidentGroupFilters = {
  status: [],
  severity: [],
  dateField: 'timestamp',
};
const GROUP: TestCaseIncidentGroup = {
  groupBy: IncidentGroupBy.TestDefinition,
  id: 'definition-id',
  name: 'tableRowCountToEqual',
  fullyQualifiedName: 'tableRowCountToEqual',
  incidentCount: 2,
};
const INCIDENTS = [{ id: 'incident-1' }, { id: 'incident-2' }];

runQueryNotificationsSynchronously();

const createQueryWrapper = () => {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false, gcTime: 0 } },
  });

  return ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
  );
};

const renderIncidents = (group?: TestCaseIncidentGroup) =>
  renderHook(
    ({ current }) =>
      useIncidentGroupIncidents({
        group: current,
        filters: FILTERS,
      }),
    { initialProps: { current: group }, wrapper: createQueryWrapper() }
  );

describe('useIncidentGroupIncidents', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockList.mockResolvedValue({
      data: INCIDENTS,
      paging: { total: 9, after: 'cursor-2' },
    });
  });

  it('should fetch nothing until a group is picked', () => {
    renderIncidents();

    expect(mockList).not.toHaveBeenCalled();
  });

  it("should list the group's incidents in the default page size", async () => {
    const { result } = renderIncidents(GROUP);

    await waitFor(() => expect(result.current.incidents).toEqual(INCIDENTS));

    expect(mockList).toHaveBeenCalledWith(
      expect.objectContaining({
        testDefinition: 'tableRowCountToEqual',
        latest: true,
        limit: 4,
      })
    );
    expect(mockList.mock.calls[0][0].offset).toBeUndefined();
    expect(result.current.isLoading).toBe(false);
    expect(result.current.paging).toEqual({ total: 9, after: 'cursor-2' });
  });

  it('should continue from the cursor and refetch in a new page size', async () => {
    const { result } = renderIncidents(GROUP);
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    const firstEnd = mockList.mock.calls[0][0].endTs;

    act(() => result.current.handlePageChange(2));

    await waitFor(() =>
      expect(mockList).toHaveBeenLastCalledWith(
        expect.objectContaining({
          offset: 'cursor-2',
          endTs: firstEnd,
          limit: 4,
        })
      )
    );

    expect(result.current.currentPage).toBe(2);

    act(() => result.current.handlePageSizeChange(8));

    await waitFor(() =>
      expect(mockList).toHaveBeenLastCalledWith(
        expect.objectContaining({ offset: undefined, limit: 8 })
      )
    );

    expect(result.current.currentPage).toBe(1);
  });

  it('should continue through an empty page with a continuation', async () => {
    mockList
      .mockResolvedValueOnce({
        data: [],
        paging: { total: 0, after: 'cursor-2' },
      })
      .mockResolvedValueOnce({ data: INCIDENTS, paging: { total: 2 } });
    const { result } = renderIncidents(GROUP);

    await waitFor(() => expect(result.current.totalPages).toBe(2));

    expect(result.current.incidents).toEqual([]);

    act(() => result.current.handlePageChange(2));

    await waitFor(() => expect(result.current.incidents).toEqual(INCIDENTS));

    expect(mockList).toHaveBeenLastCalledWith(
      expect.objectContaining({ offset: 'cursor-2' })
    );
    expect(result.current.currentPage).toBe(2);
    expect(result.current.totalPages).toBe(2);
  });

  it('should scope the incidents to the active domain', async () => {
    useDomainStore.setState({ activeDomain: 'Marketing' });

    try {
      const { result } = renderIncidents(GROUP);
      await waitFor(() => expect(result.current.isLoading).toBe(false));

      expect(mockList).toHaveBeenCalledWith(
        expect.objectContaining({ domain: 'Marketing' })
      );
    } finally {
      useDomainStore.setState({ activeDomain: DEFAULT_DOMAIN_VALUE });
    }
  });

  it('should report a failed fetch', async () => {
    mockList.mockRejectedValue(new Error('failure'));
    const { result } = renderIncidents(GROUP);

    await waitFor(() => expect(result.current.isError).toBe(true));

    expect(result.current.incidents).toEqual([]);
    // The list says so in place, so no toast repeats it.
    expect(showErrorToast).not.toHaveBeenCalled();
  });

  it('should retry a failed page', async () => {
    mockList.mockRejectedValueOnce(new Error('failure'));
    const { result } = renderIncidents(GROUP);
    await waitFor(() => expect(result.current.isError).toBe(true));

    act(() => result.current.retry());

    await waitFor(() => expect(result.current.incidents).toEqual(INCIDENTS));

    expect(result.current.isError).toBe(false);
  });

  it('should drop a response that lands after the group was closed', async () => {
    let resolveList: (value: unknown) => void = jest.fn();
    mockList.mockReturnValue(
      new Promise((resolve) => {
        resolveList = resolve;
      })
    );
    const { result, rerender } = renderIncidents(GROUP);

    rerender({ current: undefined });
    await act(async () => {
      resolveList({ data: INCIDENTS, paging: { total: 2 } });
    });

    expect(result.current.incidents).toEqual([]);
  });

  it("should not show the previous group's incidents while the next one loads", async () => {
    const { result, rerender } = renderIncidents(GROUP);
    await waitFor(() => expect(result.current.incidents).toEqual(INCIDENTS));

    mockList.mockReturnValue(new Promise(jest.fn()));
    rerender({ current: undefined });
    rerender({
      current: { ...GROUP, id: 'other-id', name: 'columnValuesToBeUnique' },
    });

    expect(result.current.incidents).toEqual([]);
    expect(result.current.paging).toBeUndefined();
    expect(result.current.isLoading).toBe(true);
  });

  it('should not refetch when the same group is handed in again as a new object', async () => {
    const { result, rerender } = renderIncidents(GROUP);
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    rerender({ current: { ...GROUP, incidentCount: 3 } });

    expect(mockList).toHaveBeenCalledTimes(1);
    expect(result.current.incidents).toEqual(INCIDENTS);
  });

  it('should read a fresh first page after an incident changes', async () => {
    const initialTime = 1_790_000_000_000;
    const updateTime = initialTime + 1_000;
    const clock = jest.spyOn(Date, 'now').mockReturnValue(initialTime);
    try {
      const { result } = renderIncidents(GROUP);
      await waitFor(() => expect(result.current.incidents).toEqual(INCIDENTS));

      act(() => result.current.handlePageChange(2));
      await waitFor(() =>
        expect(mockList).toHaveBeenLastCalledWith(
          expect.objectContaining({ endTs: initialTime, offset: 'cursor-2' })
        )
      );
      await waitFor(() => expect(result.current.isLoading).toBe(false));

      clock.mockReturnValue(updateTime);
      act(() => result.current.refresh());

      await waitFor(() =>
        expect(mockList).toHaveBeenLastCalledWith(
          expect.objectContaining({ endTs: updateTime, offset: undefined })
        )
      );

      expect(result.current.currentPage).toBe(1);
    } finally {
      clock.mockRestore();
    }
  });
});
