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
import { OperationPermission } from '../../context/PermissionProvider/PermissionProvider.interface';
import { SORT_ORDER } from '../../enums/common.enum';
import { EntityTabs } from '../../enums/entity.enum';
import { TestCaseStatus } from '../../generated/tests/testCase';
import { getIngestionPipelines } from '../../rest/ingestionPipelineAPI';
import {
  addTestCasesToLogicalTestSuiteBulk,
  getListTestCaseBySearch,
  getTestSuiteByName,
  restoreTestSuite,
  updateTestSuiteById,
} from '../../rest/testAPI';
import { getDerivedPermissionFlags } from '../../utils/PermissionDerivation';
import { showErrorToast, showSuccessToast } from '../../utils/ToastUtils';
import { useTestSuiteDetailsPage } from './useTestSuiteDetailsPage';

const mockTestSuite = {
  id: 'suite-id',
  name: 'bundle_suite',
  displayName: 'Bundle Suite',
  fullyQualifiedName: 'bundle_suite_fqn',
  description: 'suite description',
  owners: [{ id: 'owner-1', type: 'user' }],
  domains: [{ id: 'domain-1', type: 'domain' }],
  tests: [],
  deleted: false,
};

const mockPermissions = {
  ViewAll: true,
  ViewBasic: true,
  EditAll: true,
  EditOwners: true,
  EditDescription: true,
  EditDisplayName: true,
  EditTests: true,
  Delete: true,
};

// The hook now reads its own permissions via useEntityPermissions rather than the raw
// PermissionProvider context, so mocking that hook (instead of the old
// getEntityPermissionByFqn REST boundary) drives its permission-derived behavior in these
// tests — same approach as TableDetailsPageV1.test.tsx.
const mockUseEntityPermissions = jest.fn();

const setMockPermissions = (
  overrides: Partial<OperationPermission> = {},
  {
    isLoading = false,
    error = null as unknown,
  }: { isLoading?: boolean; error?: unknown } = {}
) => {
  const permissions = overrides as OperationPermission;
  mockUseEntityPermissions.mockReturnValue({
    permissions,
    isLoading,
    error,
    refresh: jest.fn(),
    ...getDerivedPermissionFlags(permissions, false),
  });
};

jest.mock('../../hooks/useEntityPermissions/useEntityPermissions', () => ({
  useEntityPermissions: (...args: unknown[]) =>
    mockUseEntityPermissions(...args),
}));

let mockTestSuiteFQN = 'bundle_suite_fqn';
let mockLocationSearch = '';
let queryClient: QueryClient;

const Wrapper = ({ children }: { children: ReactNode }) => (
  <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
);

const renderTestSuiteDetailsHook = () =>
  renderHook(() => useTestSuiteDetailsPage(), { wrapper: Wrapper });

const serveTestCasePages = (total: number) =>
  (getListTestCaseBySearch as jest.Mock).mockImplementation(
    async ({
      offset = 0,
      limit = 15,
    }: {
      offset?: number;
      limit?: number;
    }) => ({
      data: Array.from(
        { length: Math.max(0, Math.min(limit, total - offset)) },
        (_, i) => ({ id: `tc-${offset + i + 1}`, name: `tc_${offset + i + 1}` })
      ),
      paging: { total },
    })
  );

const requestedOffsets = () =>
  (getListTestCaseBySearch as jest.Mock).mock.calls.map(
    ([{ offset }]) => offset
  );

const runTimeoutsImmediately = () => {
  const originalSetTimeout = global.setTimeout.bind(global);

  return jest
    .spyOn(global, 'setTimeout')
    .mockImplementation((callback, delay, ...args) => {
      if (delay === 500 && typeof callback === 'function') {
        callback();

        return originalSetTimeout(() => undefined, 0);
      }

      return originalSetTimeout(callback, delay, ...args);
    });
};

jest.mock('../../rest/testAPI');
jest.mock('../../rest/ingestionPipelineAPI');

jest.mock('../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: () => ({
    permissions: {},
  }),
}));

jest.mock('../../hooks/useChangeSummary', () => ({
  useChangeSummary: () => ({
    changeSummary: {},
    refetch: jest.fn(),
  }),
}));

jest.mock('../../hooks/useFqn', () => ({
  useFqn: () => ({ fqn: mockTestSuiteFQN }),
}));

jest.mock('../../hooks/useEntityRules', () => ({
  useEntityRules: () => ({
    entityRules: {
      canAddMultipleDomains: true,
      canAddMultipleUserOwners: true,
      canAddMultipleTeamOwner: false,
    },
  }),
}));

jest.mock(
  '../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.component',
  () => ({
    useEntityExportModalProvider: () => ({ showModal: jest.fn() }),
  })
);

jest.mock('react-router-dom', () => ({
  useNavigate: () => jest.fn(),
}));

jest.mock('../../hooks/useCustomLocation/useCustomLocation', () => ({
  __esModule: true,
  default: () => ({
    pathname: '/test-suites/bundle_suite_fqn',
    search: mockLocationSearch,
  }),
}));

jest.mock('../../utils/TestCaseUtils', () => ({
  ExtraTestCaseDropdownOptions: jest.fn().mockReturnValue([]),
}));

jest.mock('../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

describe('useTestSuiteDetailsPage', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    queryClient = new QueryClient({
      defaultOptions: {
        queries: {
          retry: false,
          refetchOnWindowFocus: false,
          gcTime: Infinity,
        },
        mutations: { retry: false },
      },
    });
    mockTestSuiteFQN = 'bundle_suite_fqn';
    mockLocationSearch = '';
    setMockPermissions(mockPermissions);
    (getTestSuiteByName as jest.Mock).mockResolvedValue(mockTestSuite);
    (getListTestCaseBySearch as jest.Mock).mockResolvedValue({
      data: [{ id: 'tc-1', name: 'tc_1' }],
      paging: { total: 1 },
    });
    (getIngestionPipelines as jest.Mock).mockResolvedValue({
      data: [],
      paging: { total: 2 },
    });
    (updateTestSuiteById as jest.Mock).mockResolvedValue(mockTestSuite);
    (addTestCasesToLogicalTestSuiteBulk as jest.Mock).mockResolvedValue({});
    (restoreTestSuite as jest.Mock).mockResolvedValue(mockTestSuite);
  });

  it('should fetch permissions, the suite and its test cases on mount', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
    });

    expect(mockUseEntityPermissions).toHaveBeenCalledWith(
      'testSuite',
      'bundle_suite_fqn'
    );
    expect(getTestSuiteByName).toHaveBeenCalledWith(
      'bundle_suite_fqn',
      expect.objectContaining({ include: 'all' }),
      expect.objectContaining({ signal: expect.anything() })
    );

    await waitFor(() => {
      expect(result.current.testCaseResult).toHaveLength(1);
    });

    expect(result.current.ingestionPipelineCount).toBe(2);
  });

  it('should search the current suite from the first page', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
    });

    (getListTestCaseBySearch as jest.Mock).mockClear();
    (getIngestionPipelines as jest.Mock).mockClear();

    await act(async () => {
      await result.current.handleTestCaseSearch('tc_9');
    });

    expect(result.current.testCaseSearchQuery).toBe('tc_9');
    expect(result.current.pagingData.currentPage).toBe(1);
    expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1);
    expect(getListTestCaseBySearch).toHaveBeenCalledWith(
      expect.objectContaining({
        offset: 0,
        q: 'tc_9',
        testSuiteId: 'suite-id',
      }),
      expect.objectContaining({ signal: expect.anything() })
    );
    expect(getIngestionPipelines).not.toHaveBeenCalled();
  });

  it('should open Bulk Edit with the suite list filters', async () => {
    const { ExtraTestCaseDropdownOptions } = jest.requireMock(
      '../../utils/TestCaseUtils'
    );
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
    });

    await act(async () => {
      await result.current.fetchTestCases({
        testCaseStatus: TestCaseStatus.Failed,
        offset: 20,
      });
      await result.current.handleTestCaseSearch(' tc_9 ');
    });

    expect(ExtraTestCaseDropdownOptions).toHaveBeenLastCalledWith(
      mockTestSuite.fullyQualifiedName,
      expect.anything(),
      false,
      expect.anything(),
      expect.anything(),
      'testSuite',
      { testCaseStatus: TestCaseStatus.Failed, q: 'tc_9' }
    );
  });

  it('should preserve search input whitespace while normalizing the request', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
    });

    (getListTestCaseBySearch as jest.Mock).mockClear();

    await act(async () => {
      await result.current.handleTestCaseSearch('tc_9 ');
    });

    expect(result.current.testCaseSearchQuery).toBe('tc_9 ');
    expect(getListTestCaseBySearch).toHaveBeenCalledWith(
      expect.objectContaining({ q: 'tc_9' }),
      expect.any(Object)
    );
  });

  it('should preserve the search query when changing pages', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
    });

    await act(async () => {
      await result.current.handleTestCaseSearch('tc_9 ');
    });
    (getListTestCaseBySearch as jest.Mock).mockClear();

    act(() => {
      result.current.pagingData.pagingHandler({ currentPage: 2 });
    });

    await waitFor(() => {
      expect(getListTestCaseBySearch).toHaveBeenCalledWith(
        expect.objectContaining({
          offset: result.current.pagingData.pageSize,
          q: 'tc_9',
        }),
        expect.any(Object)
      );
    });
  });

  it('should preserve the search query when sorting', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
    });

    await act(async () => {
      await result.current.handleTestCaseSearch('tc_9');
    });
    (getListTestCaseBySearch as jest.Mock).mockClear();

    await act(async () => {
      await result.current.handleSortTestCase({
        sortField: 'name',
        sortType: SORT_ORDER.DESC,
      });
    });

    expect(getListTestCaseBySearch).toHaveBeenCalledWith(
      expect.objectContaining({ q: 'tc_9', sortType: 'desc' }),
      expect.any(Object)
    );
  });

  it('should clear the search and reload the first page', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
    });

    await act(async () => {
      await result.current.handleTestCaseSearch('tc_9');
    });
    (getListTestCaseBySearch as jest.Mock).mockClear();

    await act(async () => {
      await result.current.handleTestCaseSearch('');
    });

    expect(result.current.testCaseSearchQuery).toBe('');
    expect(result.current.pagingData.currentPage).toBe(1);
    expect(getListTestCaseBySearch).toHaveBeenCalledWith(
      expect.objectContaining({ offset: 0, q: undefined }),
      expect.any(Object)
    );
  });

  it('should clear the search when navigating to another suite', async () => {
    const { result, rerender } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
    });

    await act(async () => {
      await result.current.handleTestCaseSearch('tc_9');
    });

    mockTestSuiteFQN = 'another_suite_fqn';
    rerender();

    expect(result.current.testCaseSearchQuery).toBe('');
  });

  it('should default to the test cases tab and switch tabs', async () => {
    const { result } = renderTestSuiteDetailsHook();

    expect(result.current.activeTab).toBe(EntityTabs.TEST_CASES);

    act(() => {
      result.current.setActiveTab(EntityTabs.PIPELINE);
    });

    expect(result.current.activeTab).toBe(EntityTabs.PIPELINE);
  });

  it('should derive permission flags from the entity permissions', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.permissions.hasViewPermission).toBe(true);
    });

    expect(result.current.permissions.hasEditOwnerPermission).toBe(true);
    expect(result.current.permissions.hasDeletePermission).toBe(true);
    expect(result.current.canAddMultipleDomains).toBe(true);
    expect(result.current.canAddMultipleTeamOwner).toBe(false);
  });

  it('denies owner/description edit when explicitly false, even with EditAll true', async () => {
    // Explicit-deny-wins: an explicit `false` on the field-level permission must win over
    // a `true` EditAll, not be overridden by it (Task 6 Finding 1).
    setMockPermissions({
      ViewAll: true,
      ViewBasic: true,
      EditAll: true,
      EditOwners: false,
      EditDescription: false,
    });

    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.permissions.hasViewPermission).toBe(true);
    });

    expect(result.current.permissions.hasEditOwnerPermission).toBe(false);
    expect(result.current.permissions.hasEditDescriptionPermission).toBe(false);
    // The bare-EditAll flag is unaffected by the field-specific denies.
    expect(result.current.permissions.hasEditPermission).toBe(true);
  });

  it('should not fetch the suite without view permission', async () => {
    setMockPermissions({ ViewAll: false, ViewBasic: false });

    renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(mockUseEntityPermissions).toHaveBeenCalled();
    });

    expect(getTestSuiteByName).not.toHaveBeenCalled();
  });

  it('should patch the suite on owner update', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
    });

    await act(async () => {
      await result.current.onUpdateOwner([{ id: 'owner-2', type: 'user' }]);
    });

    expect(updateTestSuiteById).toHaveBeenCalledWith(
      'suite-id',
      expect.arrayContaining([
        expect.objectContaining({ path: expect.stringContaining('/owners') }),
      ])
    );
  });

  it('should normalize single domain updates into an array patch', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
    });

    await act(async () => {
      await result.current.handleDomainUpdate({
        id: 'domain-2',
        type: 'domain',
      });
    });

    expect(updateTestSuiteById).toHaveBeenCalledWith(
      'suite-id',
      expect.arrayContaining([
        expect.objectContaining({ path: expect.stringContaining('/domains') }),
      ])
    );
  });

  it('should skip description update when unchanged', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
    });

    await act(async () => {
      await result.current.onDescriptionUpdate('suite description');
    });

    expect(updateTestSuiteById).not.toHaveBeenCalled();
  });

  it('should retry stale rows until the authoritative count is indexed', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
      expect(result.current.testCaseResult).toHaveLength(1);
    });

    (getTestSuiteByName as jest.Mock).mockResolvedValue({
      ...mockTestSuite,
      tests: [
        { id: 'tc-1', type: 'testCase' },
        { id: 'tc-9', type: 'testCase' },
      ],
    });

    let resolveIndexedSearch!: (value: {
      data: Array<{ id: string; name: string }>;
      paging: { total: number };
    }) => void;
    const indexedSearch = new Promise<{
      data: Array<{ id: string; name: string }>;
      paging: { total: number };
    }>((resolve) => {
      resolveIndexedSearch = resolve;
    });
    let resolveSecondFetchStarted!: () => void;
    const secondFetchStarted = new Promise<void>((resolve) => {
      resolveSecondFetchStarted = resolve;
    });

    (getListTestCaseBySearch as jest.Mock).mockClear();
    (getListTestCaseBySearch as jest.Mock)
      .mockResolvedValueOnce({
        data: [{ id: 'tc-1', name: 'tc_1' }],
        paging: { total: 1 },
      })
      .mockImplementationOnce(() => {
        resolveSecondFetchStarted();

        return indexedSearch;
      })
      .mockResolvedValueOnce({
        data: [
          { id: 'tc-1', name: 'tc_1' },
          { id: 'tc-9', name: 'tc_9' },
        ],
        paging: { total: 2 },
      });

    const setTimeoutSpy = runTimeoutsImmediately();
    let addRequest!: Promise<void>;

    try {
      act(() => {
        addRequest = result.current.handleAddTestCaseSubmit({
          selectAll: false,
          includeIds: ['tc-9'],
          excludeIds: [],
        });
      });

      await act(async () => {
        await Promise.race([secondFetchStarted, addRequest]);
      });

      expect(getListTestCaseBySearch).toHaveBeenCalledTimes(2);
      expect(result.current.isTestCaseLoading).toBe(true);

      await act(async () => {
        resolveIndexedSearch({
          data: [
            { id: 'tc-1', name: 'tc_1' },
            { id: 'tc-9', name: 'tc_9' },
          ],
          paging: { total: 2 },
        });
        await addRequest;
      });

      expect(setTimeoutSpy).toHaveBeenCalledWith(expect.any(Function), 500);
    } finally {
      setTimeoutSpy.mockRestore();
      (getListTestCaseBySearch as jest.Mock).mockReset();
    }

    expect(result.current.testCaseResult).toEqual([
      expect.objectContaining({ id: 'tc-1' }),
      expect.objectContaining({ id: 'tc-9' }),
    ]);
    expect(result.current.pagingData.paging.total).toBe(2);
    expect(result.current.isTestCaseLoading).toBe(false);
  });

  it('should stop retrying stale rows after five attempts', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
      expect(result.current.testCaseResult).toHaveLength(1);
    });

    (getTestSuiteByName as jest.Mock).mockResolvedValue({
      ...mockTestSuite,
      tests: [
        { id: 'tc-1', type: 'testCase' },
        { id: 'tc-9', type: 'testCase' },
      ],
    });
    (getListTestCaseBySearch as jest.Mock).mockClear();
    (getListTestCaseBySearch as jest.Mock).mockResolvedValue({
      data: [{ id: 'tc-1', name: 'tc_1' }],
      paging: { total: 1 },
    });

    const setTimeoutSpy = runTimeoutsImmediately();

    try {
      await act(async () => {
        await result.current.handleAddTestCaseSubmit({
          selectAll: false,
          includeIds: ['tc-9'],
          excludeIds: [],
        });
      });

      expect(
        setTimeoutSpy.mock.calls.filter(([, delay]) => delay === 500)
      ).toHaveLength(4);
    } finally {
      setTimeoutSpy.mockRestore();
    }

    expect(getListTestCaseBySearch).toHaveBeenCalledTimes(6);
    expect(result.current.pagingData.paging.total).toBe(2);
    expect(result.current.isTestCaseLoading).toBe(false);
  });

  it('should use the suite relationship count for whitespace-only search after bulk add', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.pagingData.paging.total).toBe(1);
    });

    await act(async () => {
      await result.current.handleTestCaseSearch(' ');
    });

    let resolveOlderSearch!: (value: {
      data: Array<{ id: string; name: string }>;
      paging: { total: number };
    }) => void;
    const olderSearch = new Promise<{
      data: Array<{ id: string; name: string }>;
      paging: { total: number };
    }>((resolve) => {
      resolveOlderSearch = resolve;
    });
    let resolveRefreshedSearch!: (value: {
      data: Array<{ id: string; name: string }>;
      paging: { total: number };
    }) => void;
    const refreshedSearch = new Promise<{
      data: Array<{ id: string; name: string }>;
      paging: { total: number };
    }>((resolve) => {
      resolveRefreshedSearch = resolve;
    });

    (getListTestCaseBySearch as jest.Mock).mockClear();
    (getListTestCaseBySearch as jest.Mock)
      .mockImplementationOnce(() => olderSearch)
      .mockImplementationOnce(() => refreshedSearch)
      .mockResolvedValueOnce({
        data: [{ id: 'tc-9', name: 'tc_9' }],
        paging: { total: 2 },
      })
      .mockResolvedValueOnce({
        data: [{ id: 'tc-9', name: 'tc_9' }],
        paging: { total: 2 },
      });

    (getTestSuiteByName as jest.Mock).mockResolvedValue({
      ...mockTestSuite,
      tests: [
        { id: 'tc-1', type: 'testCase' },
        { id: 'tc-9', type: 'testCase' },
      ],
    });

    let olderRequest!: Promise<void>;
    await act(async () => {
      olderRequest = result.current.fetchTestCases();
      await Promise.resolve();
    });

    const setTimeoutSpy = runTimeoutsImmediately();

    try {
      let addRequest!: Promise<void>;
      act(() => {
        addRequest = result.current.handleAddTestCaseSubmit({
          selectAll: false,
          includeIds: ['tc-9'],
          excludeIds: [],
        });
      });

      await waitFor(
        () => {
          expect(getListTestCaseBySearch).toHaveBeenCalledTimes(2);
        },
        { timeout: 2000 }
      );

      expect(result.current.pagingData.paging.total).toBe(2);

      await act(async () => {
        resolveRefreshedSearch({
          data: [{ id: 'tc-9', name: 'tc_9' }],
          paging: { total: 1 },
        });
        await addRequest;
      });
    } finally {
      setTimeoutSpy.mockRestore();
    }

    expect(result.current.testCaseResult).toEqual([
      expect.objectContaining({ id: 'tc-9' }),
    ]);
    expect(result.current.pagingData.paging.total).toBe(2);

    await act(async () => {
      resolveOlderSearch({
        data: [{ id: 'tc-stale', name: 'tc_stale' }],
        paging: { total: 0 },
      });
      await olderRequest;
    });

    expect(result.current.testCaseResult).toEqual([
      expect.objectContaining({ id: 'tc-9' }),
    ]);
    expect(result.current.pagingData.paging.total).toBe(2);
  });

  it('should preserve a filtered search total after bulk add', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
      expect(result.current.pagingData.paging.total).toBe(1);
    });

    await act(async () => {
      await result.current.handleTestCaseSearch('tc_9');
    });

    (getTestSuiteByName as jest.Mock).mockResolvedValue({
      ...mockTestSuite,
      tests: [
        { id: 'tc-1', type: 'testCase' },
        { id: 'tc-9', type: 'testCase' },
      ],
    });
    (getListTestCaseBySearch as jest.Mock).mockClear();
    (getListTestCaseBySearch as jest.Mock)
      .mockResolvedValueOnce({
        data: [
          { id: 'tc-1', name: 'tc_1' },
          { id: 'tc-9', name: 'tc_9' },
        ],
        paging: { total: 2 },
      })
      .mockResolvedValueOnce({
        data: [{ id: 'tc-9', name: 'tc_9' }],
        paging: { total: 1 },
      });

    const setTimeoutSpy = runTimeoutsImmediately();

    try {
      await act(async () => {
        await result.current.handleAddTestCaseSubmit({
          selectAll: false,
          includeIds: ['tc-9'],
          excludeIds: [],
        });
      });
    } finally {
      setTimeoutSpy.mockRestore();
    }

    expect(result.current.pagingData.paging.total).toBe(1);
    expect(result.current.testCaseResult).toEqual([
      expect.objectContaining({ id: 'tc-9' }),
    ]);
    expect(getListTestCaseBySearch).toHaveBeenNthCalledWith(
      2,
      expect.objectContaining({ q: 'tc_9' }),
      expect.any(Object)
    );
  });

  it('should refresh the latest query after bulk indexing completes', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
    });

    await act(async () => {
      await result.current.handleTestCaseSearch('old_query');
    });

    (getTestSuiteByName as jest.Mock).mockResolvedValue({
      ...mockTestSuite,
      tests: [
        { id: 'tc-1', type: 'testCase' },
        { id: 'tc-9', type: 'testCase' },
      ],
    });

    let resolveBulkRefresh!: (value: {
      data: Array<{ id: string; name: string }>;
      paging: { total: number };
    }) => void;
    const bulkRefresh = new Promise<{
      data: Array<{ id: string; name: string }>;
      paging: { total: number };
    }>((resolve) => {
      resolveBulkRefresh = resolve;
    });

    (getListTestCaseBySearch as jest.Mock).mockClear();
    (getListTestCaseBySearch as jest.Mock)
      .mockReturnValueOnce(bulkRefresh)
      .mockResolvedValueOnce({
        data: [],
        paging: { total: 0 },
      })
      .mockResolvedValueOnce({
        data: [{ id: 'tc-new', name: 'new_query' }],
        paging: { total: 1 },
      });

    let addRequest!: Promise<void>;
    act(() => {
      addRequest = result.current.handleAddTestCaseSubmit({
        selectAll: false,
        includeIds: ['tc-9'],
        excludeIds: [],
      });
    });

    await waitFor(() => {
      expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1);
    });

    await act(async () => {
      await result.current.handleTestCaseSearch('new_query');
    });

    await waitFor(() => {
      expect(result.current.testCaseResult).toEqual([]);
    });

    await act(async () => {
      resolveBulkRefresh({
        data: [
          { id: 'tc-1', name: 'tc_1' },
          { id: 'tc-9', name: 'tc_9' },
        ],
        paging: { total: 2 },
      });
      await addRequest;
    });

    expect(getListTestCaseBySearch).toHaveBeenCalledTimes(3);
    expect(result.current.testCaseSearchQuery).toBe('new_query');
    expect(result.current.testCaseResult).toEqual([
      expect.objectContaining({ id: 'tc-new' }),
    ]);
    expect(result.current.pagingData.paging.total).toBe(1);
    expect(result.current.isTestCaseLoading).toBe(false);
  });

  it('should ignore a bulk add that finishes after navigating to another suite', async () => {
    let resolveBulkAdd!: () => void;
    const bulkAdd = new Promise<void>((resolve) => {
      resolveBulkAdd = resolve;
    });
    (addTestCasesToLogicalTestSuiteBulk as jest.Mock).mockReturnValueOnce(
      bulkAdd
    );
    (getTestSuiteByName as jest.Mock).mockImplementation((fqn: string) =>
      Promise.resolve({
        ...mockTestSuite,
        id: `${fqn}-id`,
        fullyQualifiedName: fqn,
      })
    );

    const { result, rerender } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite?.fullyQualifiedName).toBe(
        'bundle_suite_fqn'
      );
    });

    let addRequest!: Promise<void>;
    act(() => {
      addRequest = result.current.handleAddTestCaseSubmit({
        selectAll: false,
        includeIds: ['tc-9'],
        excludeIds: [],
      });
    });

    mockTestSuiteFQN = 'another_suite_fqn';
    rerender();

    await waitFor(() => {
      expect(result.current.testSuite?.fullyQualifiedName).toBe(
        'another_suite_fqn'
      );
    });
    (getTestSuiteByName as jest.Mock).mockClear();
    (getListTestCaseBySearch as jest.Mock).mockClear();

    await act(async () => {
      resolveBulkAdd();
      await addRequest;
    });

    expect(getTestSuiteByName).not.toHaveBeenCalled();
    expect(getListTestCaseBySearch).not.toHaveBeenCalled();
    expect(result.current.testSuite?.fullyQualifiedName).toBe(
      'another_suite_fqn'
    );
  });

  it('should keep refreshing after a removal until the index drops the removed rows', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testCaseResult).toHaveLength(1);
    });

    (getTestSuiteByName as jest.Mock).mockResolvedValue({
      ...mockTestSuite,
      tests: [],
    });
    (getListTestCaseBySearch as jest.Mock).mockClear();
    (getListTestCaseBySearch as jest.Mock)
      .mockResolvedValueOnce({
        data: [{ id: 'tc-1', name: 'tc_1' }],
        paging: { total: 1 },
      })
      .mockResolvedValue({ data: [], paging: { total: 0 } });

    const setTimeoutSpy = runTimeoutsImmediately();

    try {
      await act(async () => {
        await result.current.handleTestCasesRemoved();
      });

      expect(
        setTimeoutSpy.mock.calls.filter(([, delay]) => delay === 500)
      ).toHaveLength(1);
    } finally {
      setTimeoutSpy.mockRestore();
    }

    expect(result.current.testCaseResult).toEqual([]);
    expect(result.current.pagingData.paging.total).toBe(0);
    expect(result.current.isTestCaseLoading).toBe(false);
  });

  it('should report a failure to reload the suite after a removal', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
    });

    const error = new Error('suite fetch failed');
    (getTestSuiteByName as jest.Mock).mockRejectedValueOnce(error);

    await act(async () => {
      await result.current.handleTestCasesRemoved();
    });

    expect(showErrorToast).toHaveBeenCalledWith(error);
  });

  it('should step back a page when the current page past the first comes back empty', async () => {
    (getListTestCaseBySearch as jest.Mock).mockImplementation(
      async ({ offset }: { offset?: number }) =>
        offset
          ? { data: [], paging: { total: 1 } }
          : { data: [{ id: 'tc-1', name: 'tc_1' }], paging: { total: 1 } }
    );
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testCaseResult).toHaveLength(1);
    });

    act(() => {
      result.current.pagingData.pagingHandler({ currentPage: 2 });
    });

    await waitFor(() => {
      expect(result.current.pagingData.currentPage).toBe(1);
      expect(result.current.testCaseResult).toHaveLength(1);
    });

    expect(getListTestCaseBySearch).toHaveBeenLastCalledWith(
      expect.objectContaining({ offset: 0 }),
      expect.any(Object)
    );
  });

  it('should list the rows of the page restored from the URL', async () => {
    mockLocationSearch = '?currentPage=3';
    serveTestCasePages(50);
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testCaseResult[0]?.id).toBe('tc-31');
    });

    expect(result.current.pagingData.currentPage).toBe(3);
    expect(requestedOffsets()).toEqual([30]);

    act(() => {
      result.current.pagingData.pagingHandler({ currentPage: 2 });
    });

    await waitFor(() => {
      expect(result.current.testCaseResult[0]?.id).toBe('tc-16');
    });
  });

  it('should restore the page when going back to a suite from an empty one', async () => {
    serveTestCasePages(0);
    const { result, rerender } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
      expect(result.current.isTestCaseLoading).toBe(false);
    });

    (getListTestCaseBySearch as jest.Mock).mockClear();
    serveTestCasePages(50);
    (getTestSuiteByName as jest.Mock).mockResolvedValue({
      ...mockTestSuite,
      id: 'another-suite-id',
    });
    mockTestSuiteFQN = 'another_suite_fqn';
    mockLocationSearch = '?currentPage=3';
    rerender();

    await waitFor(() => {
      expect(result.current.testCaseResult[0]?.id).toBe('tc-31');
    });

    expect(result.current.pagingData.currentPage).toBe(3);
    expect(requestedOffsets()).toEqual([30]);
  });

  it('should open the last page when the page in the URL no longer exists', async () => {
    mockLocationSearch = '?currentPage=9';
    serveTestCasePages(20);
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testCaseResult[0]?.id).toBe('tc-16');
    });

    expect(result.current.pagingData.currentPage).toBe(2);
    expect(requestedOffsets()).toEqual([120, 15]);
  });

  it.each([
    {
      action: 'sorting',
      perform: (page: ReturnType<typeof useTestSuiteDetailsPage>) =>
        page.handleSortTestCase({
          sortField: 'name.keyword',
          sortType: SORT_ORDER.DESC,
        }),
    },
    {
      action: 'searching',
      perform: (page: ReturnType<typeof useTestSuiteDetailsPage>) =>
        page.handleTestCaseSearch('tc'),
    },
    {
      action: 'changing the page size',
      perform: (page: ReturnType<typeof useTestSuiteDetailsPage>) =>
        page.pagingData.onShowSizeChange?.(25),
    },
  ])(
    'should request only the first page when $action on a later page',
    async ({ perform }) => {
      mockLocationSearch = '?currentPage=3';
      serveTestCasePages(50);
      const { result } = renderTestSuiteDetailsHook();

      await waitFor(() => {
        expect(result.current.testCaseResult[0]?.id).toBe('tc-31');
      });

      (getListTestCaseBySearch as jest.Mock).mockClear();

      await act(async () => {
        await perform(result.current);
      });

      await waitFor(() => {
        expect(result.current.testCaseResult[0]?.id).toBe('tc-1');
      });

      expect(result.current.pagingData.currentPage).toBe(1);
      expect(requestedOffsets()).toEqual([0]);
    }
  );

  it('should stay on the first page when it comes back empty', async () => {
    (getListTestCaseBySearch as jest.Mock).mockResolvedValue({
      data: [],
      paging: { total: 0 },
    });
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testSuite).toEqual(mockTestSuite);
      expect(getListTestCaseBySearch).toHaveBeenCalledTimes(1);
    });

    expect(result.current.pagingData.currentPage).toBe(1);
    expect(result.current.testCaseResult).toEqual([]);
  });

  it('should surface suite fetch errors via toast', async () => {
    (getTestSuiteByName as jest.Mock).mockRejectedValueOnce(new Error('boom'));

    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(showErrorToast).toHaveBeenCalled();
    });

    expect(result.current.testSuite).toBeUndefined();
  });

  it('should clear stale test cases when a new search fails', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testCaseResult).toHaveLength(1);
    });

    (getListTestCaseBySearch as jest.Mock).mockRejectedValueOnce(
      new Error('search failed')
    );

    await act(async () => {
      await result.current.handleTestCaseSearch('missing_test_case');
    });

    await waitFor(() => {
      expect(showErrorToast).toHaveBeenCalled();
    });

    expect(result.current.testCaseResult).toEqual([]);
  });

  it('should update a test case in place via handleTestSuiteUpdate', async () => {
    const { result } = renderTestSuiteDetailsHook();

    await waitFor(() => {
      expect(result.current.testCaseResult).toHaveLength(1);
    });

    act(() => {
      result.current.handleTestSuiteUpdate({
        id: 'tc-1',
        name: 'tc_1_renamed',
      } as never);
    });

    await waitFor(() => {
      expect(result.current.testCaseResult[0].name).toBe('tc_1_renamed');
    });
  });

  describe('handleRestoreTestSuite', () => {
    it('should expose canRestore as true when EditAll is granted', async () => {
      const { result } = renderTestSuiteDetailsHook();

      await waitFor(() => {
        expect(result.current.testSuite).toEqual(mockTestSuite);
      });

      expect(result.current.canRestore).toBe(true);
    });

    it('should expose canRestore as false when EditAll is denied', async () => {
      setMockPermissions({
        ...mockPermissions,
        EditAll: false,
      });

      const { result } = renderTestSuiteDetailsHook();

      await waitFor(() => {
        expect(result.current.testSuite).toEqual(mockTestSuite);
      });

      expect(result.current.canRestore).toBe(false);
    });

    it('should restore the test suite and update the detail query', async () => {
      const { result } = renderTestSuiteDetailsHook();

      await waitFor(() => {
        expect(result.current.testSuite).toEqual(mockTestSuite);
      });

      await act(async () => {
        await result.current.handleRestoreTestSuite();
      });

      expect(restoreTestSuite).toHaveBeenCalledWith(mockTestSuite.id);
      expect(showSuccessToast).toHaveBeenCalled();
    });

    it('should return true on successful restore', async () => {
      const { result } = renderTestSuiteDetailsHook();

      await waitFor(() => {
        expect(result.current.testSuite).toEqual(mockTestSuite);
      });

      let isRestored: boolean | undefined;
      await act(async () => {
        isRestored = await result.current.handleRestoreTestSuite();
      });

      expect(isRestored).toBe(true);
    });

    it('should report restore failures without showing a success toast', async () => {
      const error = new Error('Restore failed');
      (restoreTestSuite as jest.Mock).mockRejectedValueOnce(error);

      const { result } = renderTestSuiteDetailsHook();

      await waitFor(() => {
        expect(result.current.testSuite).toEqual(mockTestSuite);
      });

      let isRestored: boolean | undefined;
      await act(async () => {
        isRestored = await result.current.handleRestoreTestSuite();
      });

      expect(showErrorToast).toHaveBeenCalledWith(error);
      expect(showSuccessToast).not.toHaveBeenCalled();
      expect(isRestored).toBe(false);
    });

    it('should return false without calling restoreTestSuite when testSuite has no id', async () => {
      // When view permission is denied the suite query never fires, so
      // testSuite stays undefined — the handler must short-circuit to false.
      setMockPermissions({ ViewAll: false, ViewBasic: false });

      const { result } = renderTestSuiteDetailsHook();

      await waitFor(() => {
        expect(mockUseEntityPermissions).toHaveBeenCalled();
      });

      (restoreTestSuite as jest.Mock).mockClear();

      let isRestored: boolean | undefined;
      await act(async () => {
        isRestored = await result.current.handleRestoreTestSuite();
      });

      expect(restoreTestSuite).not.toHaveBeenCalled();
      expect(isRestored).toBe(false);
    });
  });
});
