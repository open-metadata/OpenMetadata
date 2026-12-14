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
import { renderHook, waitFor } from '@testing-library/react';
import { act } from 'react';
import { TEST_CASE_FILTERS } from '../../../constants/profiler.constant';
import { DataQualityPageTabs } from '../../../enums/DataQuality.enum';
import { TabSpecificField } from '../../../enums/entity.enum';
import { TestCase, TestCaseStatus } from '../../../generated/tests/testCase';
import { Include } from '../../../generated/type/include';
import { getListTestCaseBySearch } from '../../../rest/testAPI';
import { TestCaseSearchParams } from '../DataQuality.interface';
import { useTestCaseList, UseTestCaseListProps } from './useTestCaseList';

jest.mock('../../../rest/testAPI', () => ({
  ...jest.requireActual('../../../rest/testAPI'),
  getListTestCaseBySearch: jest
    .fn()
    .mockResolvedValue({ data: [], paging: { total: 0 } }),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  ...jest.requireActual('../../../utils/ToastUtils'),
  showErrorToast: jest.fn(),
}));

const DEFAULT_SELECTED_FILTERS = [
  TEST_CASE_FILTERS.status,
  TEST_CASE_FILTERS.type,
  TEST_CASE_FILTERS.table,
  TEST_CASE_FILTERS.tags,
];

const buildProps = (
  overrides: Partial<UseTestCaseListProps> = {}
): UseTestCaseListProps => ({
  params: {},
  selectedFilter: [...DEFAULT_SELECTED_FILTERS],
  setSelectedFilter: jest.fn(),
  searchValue: '',
  form: { setFieldsValue: jest.fn(), resetFields: jest.fn() },
  getInitialOptions: jest.fn(),
  tab: DataQualityPageTabs.TEST_CASES,
  currentPage: 1,
  pageSize: 10,
  paging: { after: '', before: '', total: 0 },
  handlePageChange: jest.fn(),
  handlePageSizeChange: jest.fn(),
  handlePagingChange: jest.fn(),
  showPagination: true,
  ...overrides,
});

const renderList = (overrides: Partial<UseTestCaseListProps> = {}) => {
  const props = buildProps(overrides);
  const rendered = renderHook(() => useTestCaseList(props));

  return { ...rendered, props };
};

const lastPayload = () =>
  (getListTestCaseBySearch as jest.Mock).mock.calls.at(-1)?.[0];

describe('useTestCaseList', () => {
  beforeEach(() => {
    (getListTestCaseBySearch as jest.Mock).mockClear();
    (getListTestCaseBySearch as jest.Mock).mockResolvedValue({
      data: [],
      paging: { total: 0 },
    });
  });

  it('should return the data concern shape with an empty list that starts loading', () => {
    const { result } = renderList();

    expect(Array.isArray(result.current.testCase)).toBe(true);
    expect(result.current.testCase).toEqual([]);
    expect(typeof result.current.setTestCase).toBe('function');
    expect(typeof result.current.isLoading).toBe('boolean');
    expect(typeof result.current.fetchTestCases).toBe('function');
    expect(typeof result.current.sortTestCase).toBe('function');
    expect(typeof result.current.pagingData).toBe('object');
    expect(result.current.showPagination).toBe(true);
  });

  it('should fetch test cases on mount with the pinned request payload on the test-cases tab', async () => {
    renderList();

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1)
    );

    const payload = lastPayload();

    expect(payload.fields).toEqual([
      TabSpecificField.TEST_CASE_RESULT,
      TabSpecificField.TESTSUITE,
      TabSpecificField.INCIDENT_ID,
      TabSpecificField.INCIDENT_STATUS,
    ]);
    expect(payload.includeAllTests).toBe(true);
    expect(payload.limit).toBe(10);
    expect(payload.offset).toBe(0);
    expect(payload.q).toBeUndefined();
    expect(payload.testCaseStatus).toBeUndefined();
    expect(payload.sortField).toBe('testCaseResult.timestamp');
    expect(payload.sortType).toBe('desc');
  });

  it('should wrap the searchValue in wildcards as the q param', async () => {
    renderList({ searchValue: 'orders' });

    await waitFor(() => expect(getListTestCaseBySearch).toHaveBeenCalled());

    expect(lastPayload().q).toBe('orders');
  });

  it('should send a reserved-character term verbatim, since the server parses q as literal text', async () => {
    const url = 'https://example.com/data-quality/test-case-results';
    renderList({ searchValue: url });

    await waitFor(() => expect(getListTestCaseBySearch).toHaveBeenCalled());

    expect(lastPayload().q).toBe(url);
  });

  it('should pass a non-empty testCaseStatus through as-is', async () => {
    renderList({
      params: { testCaseStatus: TestCaseStatus.Failed },
    });

    await waitFor(() => expect(getListTestCaseBySearch).toHaveBeenCalled());

    expect(lastPayload().testCaseStatus).toBe(TestCaseStatus.Failed);
  });

  it('should apply a redirected lastRunRange to the list request', async () => {
    const { result } = renderList({
      params: {
        lastRunRange: { startTs: 100, endTs: 200 },
      },
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(lastPayload()).toEqual(
      expect.objectContaining({
        startTimestamp: 100,
        endTimestamp: 200,
      })
    );
  });

  it('should leave the list empty and stop loading when the list API refuses the caller', async () => {
    (getListTestCaseBySearch as jest.Mock).mockRejectedValueOnce({
      response: { status: 403 },
    });

    const { result } = renderList();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1);
    expect(result.current.testCase).toEqual([]);
  });

  it('should not fetch and should stop loading when the tab is not the test-cases tab', async () => {
    const { result } = renderList({
      tab: DataQualityPageTabs.TEST_SUITES,
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getListTestCaseBySearch).not.toHaveBeenCalled();
  });

  it('should apply the URL params through setSelectedFilter, getInitialOptions and the form before fetching', async () => {
    const { props } = renderList({
      params: { serviceName: 'sample_data' },
    });

    await waitFor(() => expect(getListTestCaseBySearch).toHaveBeenCalled());

    expect(props.getInitialOptions).toHaveBeenCalledWith(
      TEST_CASE_FILTERS.service,
      true
    );
    expect(props.getInitialOptions).toHaveBeenCalledWith(
      TEST_CASE_FILTERS.status,
      true
    );

    const updatedValue = (props.setSelectedFilter as jest.Mock).mock
      .calls[0][0];

    expect(updatedValue).toEqual([
      ...DEFAULT_SELECTED_FILTERS,
      TEST_CASE_FILTERS.service,
    ]);
    expect(props.form?.setFieldsValue).toHaveBeenCalledWith({
      serviceName: 'sample_data',
    });
  });

  it('should normalize a single URL status for the multi-select form', async () => {
    const { props } = renderList({
      params: { testCaseStatus: TestCaseStatus.Failed },
    });

    await waitFor(() => expect(getListTestCaseBySearch).toHaveBeenCalled());

    expect(props.form?.setFieldsValue).toHaveBeenCalledWith({
      testCaseStatus: [TestCaseStatus.Failed],
    });
  });

  it('should change the page and fetch the requested page once the paging hook reports it', async () => {
    const { result, props, rerender } = renderList();

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1)
    );

    act(() => {
      result.current.pagingData.pagingHandler({ currentPage: 3 });
    });

    expect(props.handlePageChange).toHaveBeenCalledWith(3);

    props.currentPage = 3;
    rerender();

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenLastCalledWith(
        expect.objectContaining({ offset: 20 })
      )
    );

    expect(getListTestCaseBySearch).toHaveBeenCalledTimes(2);
  });

  it('should move to the previous page after removing the last row on a later page', async () => {
    (getListTestCaseBySearch as jest.Mock).mockResolvedValue({
      data: [{ id: 'only-row' }],
      paging: { total: 21 },
    });
    const { result, props, rerender } = renderList({ currentPage: 3 });

    await waitFor(() => expect(result.current.testCase).toHaveLength(1));
    (getListTestCaseBySearch as jest.Mock).mockClear();

    act(() => {
      result.current.handleAfterDeleteAction();
    });

    expect(props.handlePageChange).toHaveBeenCalledWith(2);

    props.currentPage = 2;
    rerender();

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenCalledWith(
        expect.objectContaining({ offset: 10 })
      )
    );
  });

  it('should refetch the page it stays on after removing one of several rows', async () => {
    (getListTestCaseBySearch as jest.Mock).mockResolvedValue({
      data: [{ id: 'row-1' }, { id: 'row-2' }],
      paging: { total: 22 },
    });
    const { result, props } = renderList({ currentPage: 3 });

    await waitFor(() => expect(result.current.testCase).toHaveLength(2));
    (getListTestCaseBySearch as jest.Mock).mockClear();

    act(() => {
      result.current.handleAfterDeleteAction();
    });

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenCalledWith(
        expect.objectContaining({ offset: 20 })
      )
    );

    expect(props.handlePageChange).not.toHaveBeenCalled();
    expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1);
  });

  it('should persist the sort options across later fetches after sortTestCase', async () => {
    const { result, props, rerender } = renderList();

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1)
    );

    await act(async () => {
      await result.current.sortTestCase({
        sortField: 'name',
        sortType: 'asc',
      } as unknown as TestCaseSearchParams);
    });

    expect(getListTestCaseBySearch).toHaveBeenLastCalledWith(
      expect.objectContaining({ sortField: 'name', sortType: 'asc' })
    );

    act(() => {
      result.current.pagingData.pagingHandler({ currentPage: 2 });
    });
    props.currentPage = 2;
    rerender();

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenLastCalledWith(
        expect.objectContaining({
          sortField: 'name',
          sortType: 'asc',
          offset: 10,
        })
      )
    );
  });

  it('should move the pager to the first page and fetch it once when sorting from a later page', async () => {
    const { result, props, rerender } = renderList({ currentPage: 3 });

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1)
    );
    (getListTestCaseBySearch as jest.Mock).mockClear();

    await act(async () => {
      await result.current.sortTestCase({
        sortField: 'name.keyword',
        sortType: 'asc',
      } as unknown as TestCaseSearchParams);
    });

    expect(props.handlePageChange).toHaveBeenCalledWith(1);

    props.currentPage = 1;
    rerender();

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenCalledWith(
        expect.objectContaining({
          sortField: 'name.keyword',
          sortType: 'asc',
          offset: 0,
        })
      )
    );

    expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1);
  });

  it('should fetch non-deleted test cases by default', async () => {
    const { result } = renderList();

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1)
    );

    expect(lastPayload().include).toBe(Include.NonDeleted);
    expect(result.current.showDeleted).toBe(false);
  });

  it('should reset once and fetch the first deleted page when visibility changes', async () => {
    const { result, props, rerender } = renderList({ currentPage: 3 });

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1)
    );
    (props.handlePageChange as jest.Mock).mockClear();

    act(() => {
      result.current.handleShowDeletedChange(true);
    });

    expect(props.handlePageChange).toHaveBeenCalledTimes(1);
    expect(props.handlePageChange).toHaveBeenCalledWith(1);

    props.currentPage = 1;
    rerender();

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenLastCalledWith(
        expect.objectContaining({
          include: Include.Deleted,
          offset: 0,
        })
      )
    );
  });

  it('should ignore a stale response after deleted visibility changes', async () => {
    let resolveActive!: (value: {
      data: TestCase[];
      paging: { total: number };
    }) => void;
    let resolveDeleted!: (value: {
      data: TestCase[];
      paging: { total: number };
    }) => void;
    const activeResponse = new Promise((resolve) => {
      resolveActive = resolve;
    });
    const deletedResponse = new Promise((resolve) => {
      resolveDeleted = resolve;
    });

    (getListTestCaseBySearch as jest.Mock)
      .mockReturnValueOnce(activeResponse)
      .mockReturnValueOnce(deletedResponse);

    const { result } = renderList();

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1)
    );

    act(() => {
      result.current.handleShowDeletedChange(true);
    });

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenCalledTimes(2)
    );

    await act(async () => {
      resolveDeleted({
        data: [{ id: 'deleted' }] as TestCase[],
        paging: { total: 1 },
      });
      await Promise.resolve();
    });

    await act(async () => {
      resolveActive({
        data: [{ id: 'active' }] as TestCase[],
        paging: { total: 1 },
      });
      await Promise.resolve();
    });

    expect(result.current.testCase).toEqual([{ id: 'deleted' }]);
  });

  it('should expose a number-based pagingData wired to the injected paging bag', async () => {
    const { result, props } = renderList();

    await waitFor(() =>
      expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1)
    );

    const { pagingData } = result.current;

    expect(pagingData.isNumberBased).toBe(true);
    expect(pagingData.paging).toBe(props.paging);
    expect(pagingData.currentPage).toBe(1);
    expect(pagingData.pageSize).toBe(10);
    expect(pagingData.onShowSizeChange).toBe(props.handlePageSizeChange);
    expect(typeof pagingData.pagingHandler).toBe('function');
  });
});
