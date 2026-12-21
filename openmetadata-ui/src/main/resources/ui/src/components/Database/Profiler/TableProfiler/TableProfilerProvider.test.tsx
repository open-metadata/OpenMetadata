/*
 *  Copyright 2024 Collate.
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
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { useContext } from 'react';
import { useParams } from 'react-router-dom';
import { OperationPermission } from '../../../../context/PermissionProvider/PermissionProvider.interface';
import { Table, TableType } from '../../../../generated/entity/data/table';
import { useFqn } from '../../../../hooks/useFqn';
import { MOCK_TABLE } from '../../../../mocks/TableData.mock';
import { getLatestTableProfileByFqn } from '../../../../rest/tableAPI';
import { getListTestCaseBySearch } from '../../../../rest/testAPI';
import {
  TableProfilerContext,
  TableProfilerProvider,
} from './TableProfilerProvider';

// Mock dependencies
jest.mock('../../../../hooks/useCustomLocation/useCustomLocation', () => {
  return jest
    .fn()
    .mockImplementation(() => ({ search: '?activeTab=Data%20Quality' }));
});

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useParams: jest.fn().mockReturnValue({ subTab: 'data-quality' }),
}));

// Create a mock for usePaging that tracks state changes
const mockPagingState = { total: 0 };
const mockHandlePagingChange = jest.fn((newPaging) => {
  mockPagingState.total = newPaging.total;
});

jest.mock('../../../../hooks/paging/usePaging', () => ({
  usePaging: jest.fn(() => ({
    handlePagingChange: mockHandlePagingChange,
    pageSize: 10,
    paging: mockPagingState,
  })),
}));
jest.mock('../../../../rest/tableAPI', () => ({
  getLatestTableProfileByFqn: jest.fn().mockResolvedValue({}),
  getTableDetailsByFQN: jest.fn().mockResolvedValue({}),
}));
jest.mock('../../../../rest/testAPI', () => ({
  getListTestCaseBySearch: jest
    .fn()
    .mockResolvedValue({ data: [], paging: {} }),
  TestCaseType: {
    all: 'all',
    table: 'table',
    column: 'column',
  },
}));
jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));
jest.mock('../../../../utils/TablePureUtils', () => ({
  generateEntityLink: jest.fn().mockReturnValue('entityLink'),
}));
jest.mock('../../../../hooks/useFqn', () => ({
  useFqn: jest.fn().mockReturnValue('table1'),
}));
jest.mock('../../../../constants/profiler.constant', () => ({
  DEFAULT_RANGE_DATA: {
    startTs: 1710825218156,
    endTs: 1711084418157,
  },
  DEFAULT_SELECTED_RANGE: {
    key: 'last7Days',
    title: 'Last 7 days',
    days: 7,
  },
}));

jest.mock('../../../../constants/DataInsight.constants', () => ({
  INITIAL_CHART_FILTER: {
    startTs: 1710825218156,
    endTs: 1711084418157,
  },
}));
jest.mock('./ProfilerSettingsModal/ProfilerSettingsModal', () =>
  jest.fn().mockReturnValue(<div>ProfilerSettingsModal.component</div>)
);
jest.mock(
  '../../../DataQuality/AddDataQualityTest/components/TestCaseFormDrawer',
  () => jest.fn().mockReturnValue(null)
);
jest.mock('../../../DataQuality/CustomMetricForm/CustomMetricFormDrawer', () =>
  jest.fn(
    ({
      open,
      isColumnMetric,
      metric,
      onClose,
    }: {
      open: boolean;
      isColumnMetric: boolean;
      metric?: { name: string };
      onClose: () => void;
    }) => {
      const { TableProfilerContext: ProfilerContext } = jest.requireActual(
        './TableProfilerProvider'
      );
      const profilerContext = jest
        .requireActual('react')
        .useContext(ProfilerContext);

      return open ? (
        <div data-testid="custom-metric-drawer">
          <span data-testid="drawer-column-metric">
            {String(isColumnMetric)}
          </span>
          <span data-testid="drawer-metric">{metric?.name ?? 'new'}</span>
          <span data-testid="drawer-permissions">
            {String(profilerContext.permissions)}
          </span>
          <span data-testid="drawer-profiling-enabled">
            {String(profilerContext.isProfilingEnabled)}
          </span>
          <span data-testid="drawer-column-tests">
            {String(
              profilerContext.testCaseSummary?.[
                'sample.db.schema.table.address_id'
              ]?.total
            )}
          </span>
          <button onClick={onClose}>close drawer</button>
        </div>
      ) : null;
    }
  )
);
jest.mock('../../../../rest/dataQualityDashboardAPI', () => ({
  fetchTestCaseResultByTestSuiteId: jest.fn().mockResolvedValue({
    data: [
      {
        document_count: '2',
        entityFQN: 'sample.db.schema.table.address_id',
        'testCaseResult.testCaseStatus': 'success',
      },
      {
        document_count: '1',
        entityFQN: 'sample.db.schema.table.address_id',
        'testCaseResult.testCaseStatus': 'failed',
      },
    ],
  }),
}));
jest.mock('../../../../constants/constants', () => ({
  NO_DATA_PLACEHOLDER: jest.requireActual('../../../../constants/constants')
    .NO_DATA_PLACEHOLDER,
  PAGE_SIZE: 10,
  ROUTES: {
    OBSERVABILITY_ALERTS: '/observability-alerts',
  },
}));

jest.mock('../../../../constants/LeftSidebar.constants', () => ({
  SIDEBAR_NESTED_KEYS: {},
  SIDEBAR_LIST: [],
}));
const mockPermissions = {
  ViewAll: true,
  ViewBasic: true,
  ViewTests: true,
} as OperationPermission;

// Test component to access context and display state
const TestComponent = () => {
  const context = useContext(TableProfilerContext);
  if (!context) {
    return <div>No Context</div>;
  }

  const { allTestCases, testCasePaging, table } = context;

  return (
    <div>
      <div data-testid="test-cases-count">{allTestCases.length}</div>
      <div data-testid="paging-total">{testCasePaging.paging?.total || 0}</div>
      <div data-testid="table-test-suite">
        {table?.testSuite?.name || 'no-test-suite'}
      </div>
    </div>
  );
};

describe('TableProfilerProvider', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    // Reset mock paging state
    mockPagingState.total = 0;
  });

  it('renders children without crashing', async () => {
    await act(async () => {
      render(
        <TableProfilerProvider permissions={mockPermissions} table={MOCK_TABLE}>
          <div>Test Children</div>
        </TableProfilerProvider>
      );
    });

    expect(await screen.findByText('Test Children')).toBeInTheDocument();

    // Wait for async operations to complete
    await waitFor(() => {
      expect(screen.getByText('Test Children')).toBeInTheDocument();
    });
  });

  it('test cases should be fetch on data quality tab', async () => {
    await act(async () => {
      render(
        <TableProfilerProvider permissions={mockPermissions} table={MOCK_TABLE}>
          <div>Test Children</div>
        </TableProfilerProvider>
      );
    });

    const mockGetListTestCase = getListTestCaseBySearch as jest.Mock;

    await waitFor(() => {
      expect(mockGetListTestCase).toHaveBeenCalledTimes(1);
      expect(mockGetListTestCase).toHaveBeenCalledWith({
        entityLink: 'entityLink',
        fields: ['testCaseResult', 'incidentId', 'incidentStatus'],
        includeAllTests: true,
        includePermissions: true,
        limit: 10,
        include: 'non-deleted',
      });
    });
  });

  it('test cases should be fetch on data quality tab with deleted', async () => {
    await act(async () => {
      render(
        <TableProfilerProvider
          permissions={mockPermissions}
          table={{ ...MOCK_TABLE, deleted: true }}>
          <div>Test Children</div>
        </TableProfilerProvider>
      );
    });

    const mockGetListTestCase = getListTestCaseBySearch as jest.Mock;

    await waitFor(() => {
      expect(mockGetListTestCase).toHaveBeenCalledTimes(1);
      expect(mockGetListTestCase).toHaveBeenCalledWith({
        entityLink: 'entityLink',
        fields: ['testCaseResult', 'incidentId', 'incidentStatus'],
        includeAllTests: true,
        includePermissions: true,
        limit: 10,
        include: 'deleted',
      });
    });
  });

  describe('State Management for Test Cases', () => {
    it('should initialize with empty test cases array and zero pagination', async () => {
      const mockTable = { ...MOCK_TABLE, testSuite: undefined };

      await act(async () => {
        render(
          <TableProfilerProvider
            permissions={mockPermissions}
            table={mockTable}>
            <TestComponent />
          </TableProfilerProvider>
        );
      });

      // Wait for component to initialize
      await waitFor(() => {
        expect(screen.getByTestId('test-cases-count')).toBeInTheDocument();
      });

      // Initial state should be empty
      expect(screen.getByTestId('table-test-suite')).toHaveTextContent(
        'no-test-suite'
      );
      expect(screen.getByTestId('test-cases-count')).toHaveTextContent('0');
      expect(screen.getByTestId('paging-total')).toHaveTextContent('0');
    });

    it('should provide context values to consuming components', async () => {
      await act(async () => {
        render(
          <TableProfilerProvider
            permissions={mockPermissions}
            table={MOCK_TABLE}>
            <TestComponent />
          </TableProfilerProvider>
        );
      });

      await waitFor(() => {
        expect(screen.getByTestId('test-cases-count')).toBeInTheDocument();
        expect(screen.getByTestId('paging-total')).toBeInTheDocument();
        expect(screen.getByTestId('table-test-suite')).toBeInTheDocument();
      });
    });
  });

  describe('Custom metric drawer', () => {
    const DrawerOpener = () => {
      const { onCustomMetricDrawerOpen } = useContext(TableProfilerContext);

      return (
        <>
          <button onClick={() => onCustomMetricDrawerOpen(false)}>
            add table metric
          </button>
          <button
            onClick={() =>
              onCustomMetricDrawerOpen(true, {
                name: 'column_metric',
                expression: 'SELECT 1',
                columnName: 'address_id',
              })
            }>
            edit column metric
          </button>
        </>
      );
    };

    const renderProvider = async () => {
      await act(async () => {
        render(
          <TableProfilerProvider
            permissions={mockPermissions}
            table={{
              ...MOCK_TABLE,
              testSuite: { id: 'suite-id', type: 'testSuite' },
            }}>
            <DrawerOpener />
          </TableProfilerProvider>
        );
      });
    };

    it('opens one shared drawer for adding and editing, with a read-only profiler context', async () => {
      await renderProvider();

      expect(
        screen.queryByTestId('custom-metric-drawer')
      ).not.toBeInTheDocument();

      fireEvent.click(screen.getByText('add table metric'));

      expect(
        await screen.findByTestId('drawer-column-metric')
      ).toHaveTextContent('false');
      expect(screen.getByTestId('drawer-metric')).toHaveTextContent('new');

      // The preview reads the profiler's data (test summary, profiling state)…
      await waitFor(() =>
        expect(screen.getByTestId('drawer-column-tests')).toHaveTextContent('3')
      );

      expect(screen.getByTestId('drawer-profiling-enabled')).toHaveTextContent(
        'false'
      );
      // …but not its permissions, so its metric graphs offer no edit/delete.
      expect(screen.getByTestId('drawer-permissions')).toHaveTextContent(
        'undefined'
      );

      fireEvent.click(screen.getByText('edit column metric'));

      expect(screen.getByTestId('drawer-column-metric')).toHaveTextContent(
        'true'
      );
      expect(screen.getByTestId('drawer-metric')).toHaveTextContent(
        'column_metric'
      );

      fireEvent.click(screen.getByText('close drawer'));

      expect(
        screen.queryByTestId('custom-metric-drawer')
      ).not.toBeInTheDocument();
    });
  });

  describe('Overall summary', () => {
    const SummaryValues = () => {
      const { overallSummary } = useContext(TableProfilerContext);

      return (
        <>
          {overallSummary?.map((item) => (
            <span data-testid={item.key} key={item.key}>
              {item.value}
            </span>
          ))}
        </>
      );
    };

    const renderSummary = async (
      profile?: Table['profile'],
      table = MOCK_TABLE
    ) => {
      (useParams as jest.Mock).mockReturnValue({ subTab: 'table-profile' });
      (useFqn as jest.Mock).mockReturnValue({ fqn: 'sample.db.schema.table' });
      jest.mocked(getLatestTableProfileByFqn).mockResolvedValueOnce({
        ...table,
        profile,
      });

      await act(async () => {
        render(
          <TableProfilerProvider permissions={mockPermissions} table={table}>
            <SummaryValues />
          </TableProfilerProvider>
        );
      });
    };

    afterEach(() => {
      (useParams as jest.Mock).mockReturnValue({ subTab: 'data-quality' });
      (useFqn as jest.Mock).mockReturnValue('table1');
    });

    it('shows the no-data placeholder for row count, size and created date of a never-profiled table', async () => {
      await renderSummary();

      await waitFor(() =>
        expect(getLatestTableProfileByFqn).toHaveBeenCalled()
      );

      expect(screen.getByTestId('row-count')).toHaveTextContent('--');
      expect(screen.getByTestId('size')).toHaveTextContent('--');
      expect(screen.getByTestId('created-date')).toHaveTextContent('--');
    });

    it('shows the persisted column count for a semantic view without a row count', async () => {
      await renderSummary(
        { timestamp: 1711084418157, columnCount: 3 },
        {
          ...MOCK_TABLE,
          tableType: TableType.SemanticView,
          columns: MOCK_TABLE.columns.slice(0, 2),
          profile: undefined,
        }
      );

      expect(screen.getByTestId('column-count')).toHaveTextContent(/^3$/);
      expect(screen.getByTestId('row-count')).toHaveTextContent('--');
    });

    it('shows the profiled values, keeping a real zero row count', async () => {
      await renderSummary({
        timestamp: 1711084418157,
        rowCount: 0,
        sizeInByte: 2048,
      });

      await waitFor(() =>
        expect(screen.getByTestId('size')).toHaveTextContent('2.00 KB')
      );

      expect(screen.getByTestId('row-count')).toHaveTextContent(/^0$/);
    });

    it('shows the placeholder for size when the profile has no sizeInByte', async () => {
      await renderSummary({ timestamp: 1711084418157, rowCount: 1500 });

      await waitFor(() =>
        expect(screen.getByTestId('row-count')).toHaveTextContent('1,500')
      );

      expect(screen.getByTestId('size')).toHaveTextContent('--');
    });
  });
});
