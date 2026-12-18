/*
 *  Copyright 2022 Collate.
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
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { MOCK_TABLE } from '../../../../../mocks/TableData.mock';
import { useTableProfiler } from '../TableProfilerProvider';
import ColumnProfileTable from './ColumnProfileTable';

jest.mock('@openmetadata/ui-core-components', () => {
  const Table = Object.assign(
    jest
      .fn()
      .mockImplementation(({ children }: { children: React.ReactNode }) => (
        <div data-testid="column-profile-table">{children}</div>
      )),
    {
      Header: jest
        .fn()
        .mockImplementation(
          ({
            children,
            columns,
          }: {
            children: (col: unknown) => React.ReactNode;
            columns?: unknown[];
          }) => <thead>{columns?.map(children)}</thead>
        ),
      Head: jest
        .fn()
        .mockImplementation(
          ({
            isRowHeader,
            label,
          }: {
            isRowHeader?: boolean;
            label: string;
          }) => (
            <th data-row-header={isRowHeader ? 'true' : undefined}>{label}</th>
          )
        ),
      Body: jest
        .fn()
        .mockImplementation(
          ({
            children,
            items,
            renderEmptyState,
          }: {
            children: (item: unknown) => React.ReactNode;
            items?: unknown[];
            renderEmptyState?: () => React.ReactNode;
          }) => (items?.length ? items.map(children) : renderEmptyState?.())
        ),
      Row: jest
        .fn()
        .mockImplementation(({ children }: { children: React.ReactNode }) => (
          <tr>{children}</tr>
        )),
      Cell: jest
        .fn()
        .mockImplementation(({ children }: { children: React.ReactNode }) => (
          <td>{children}</td>
        )),
    }
  );

  const InputMock = jest
    .fn()
    .mockImplementation(
      ({
        inputDataTestId,
        value,
        onChange,
        placeholder,
      }: {
        inputDataTestId?: string;
        value?: string;
        onChange?: (value: string) => void;
        placeholder?: string;
      }) => (
        <input
          aria-label={placeholder ?? 'search'}
          data-testid={inputDataTestId ?? 'searchbar'}
          placeholder={placeholder}
          value={value ?? ''}
          onChange={(e) => onChange?.(e.target.value)}
        />
      )
    );

  return {
    EmptyPlaceholder: jest.requireActual('@openmetadata/ui-core-components')
      .EmptyPlaceholder,
    Input: InputMock,
    Skeleton: () => (
      <span aria-hidden="true" data-testid="table-loading-skeleton" />
    ),
    Table,
    Typography: ({ children }: { children: React.ReactNode }) => (
      <span>{children}</span>
    ),
  };
});

jest.mock('../../../../common/SummaryCard/SummaryCardV1', () =>
  jest.fn().mockImplementation(({ title, value }) => (
    <div data-testid="summary-card-v1">
      <span>{title}</span>
      <span>{value}</span>
    </div>
  ))
);

jest.mock('../NoProfilerBanner/NoProfilerBanner.component', () =>
  jest.fn().mockImplementation(() => <div>NoProfilerBanner</div>)
);

jest.mock('../SingleColumnProfile', () =>
  jest.fn().mockImplementation(() => <div>SingleColumnProfile</div>)
);

jest.mock('../../../../common/NextPrevious/NextPrevious', () =>
  jest.fn().mockReturnValue(<div data-testid="next-previous" />)
);

jest.mock('../../../../../utils/FqnUtils', () => ({
  getTableFQNFromColumnFQN: jest.fn().mockImplementation((fqn) => fqn),
}));

jest.mock('../../../../../utils/NumberUtils', () => ({
  formatNumberWithComma: jest.fn().mockImplementation((v) => String(v)),
  calculatePercentage: jest
    .fn()
    .mockImplementation(
      (
        numerator: number,
        denominator: number,
        precision: number,
        format: boolean
      ) => {
        if (denominator === 0) {
          return format ? '0%' : 0;
        }
        const value = Number.parseFloat(
          ((numerator / denominator) * 100).toFixed(precision)
        );

        return format ? `${value}%` : value;
      }
    ),
}));

jest.mock('../../../../../utils/TablePureUtils', () => ({
  pruneEmptyChildren: jest.fn().mockImplementation((data) => data),
}));

jest.mock('../../../../../hooks/useFqn', () => ({
  useFqn: jest.fn().mockReturnValue({ fqn: '' }),
}));

jest.mock('../../../../../hooks/useCustomLocation/useCustomLocation', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue({ search: '', pathname: '/test' }),
}));

jest.mock('../../../../../rest/tableAPI', () => ({
  getTableColumnsByFQN: jest.fn().mockResolvedValue({
    data: [],
    paging: { total: 0 },
  }),
  searchTableColumnsByFQN: jest.fn().mockResolvedValue({
    data: [],
    paging: { total: 0 },
  }),
}));

jest.mock('../TableProfilerProvider', () => ({
  useTableProfiler: jest.fn().mockImplementation(() => ({
    tableProfiler: MOCK_TABLE,
    permissions: {
      EditAll: true,
      EditTests: true,
      EditDataProfile: true,
      ViewDataProfile: true,
      ViewAll: true,
    },
    isTestsLoading: false,
    isProfilerDataLoading: false,
    overallSummary: [],
    isProfilingEnabled: true,
    testCaseSummary: {},
  })),
}));

describe('Test ColumnProfileTable component', () => {
  beforeEach(() => {
    cleanup();
  });

  afterEach(() => {
    const { useFqn } = jest.requireMock('../../../../../hooks/useFqn');
    const { getTableColumnsByFQN } = jest.requireMock(
      '../../../../../rest/tableAPI'
    );
    useFqn.mockReturnValue({ fqn: '' });
    getTableColumnsByFQN.mockReset();
    getTableColumnsByFQN.mockResolvedValue({ data: [], paging: { total: 0 } });
  });

  it('should render without crashing', async () => {
    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });

    expect(
      await screen.findByTestId('column-profile-table-container')
    ).toBeInTheDocument();
    expect(await screen.findByTestId('searchbar')).toBeInTheDocument();
  });

  it('should render the search bar right-aligned at half width', async () => {
    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });

    expect(await screen.findByTestId('search-bar-container')).toHaveClass(
      'tw:ml-auto',
      'tw:w-1/2'
    );
  });

  it('should show row skeletons while column data is loading', async () => {
    let resolveColumns!: (value: {
      data: unknown[];
      paging: { total: number };
    }) => void;
    const { getTableColumnsByFQN } = jest.requireMock(
      '../../../../../rest/tableAPI'
    );
    const { useFqn } = jest.requireMock('../../../../../hooks/useFqn');
    useFqn.mockReturnValueOnce({ fqn: 'test.table' });
    getTableColumnsByFQN.mockReturnValueOnce(
      new Promise((resolve) => {
        resolveColumns = resolve;
      })
    );

    render(<ColumnProfileTable />, { wrapper: MemoryRouter });

    await waitFor(() => {
      expect(
        screen.getByTestId('column-profile-table-loading-skeletons')
      ).toBeInTheDocument();
    });

    expect(screen.getAllByTestId('table-loading-skeleton')).toHaveLength(5);

    await act(async () => {
      resolveColumns({ data: [], paging: { total: 0 } });
    });

    expect(
      screen.queryByTestId('column-profile-table-loading-skeletons')
    ).not.toBeInTheDocument();
  });

  it('should mark the name column as the row header', async () => {
    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });

    expect(
      await screen.findByRole('columnheader', { name: 'label.name' })
    ).toHaveAttribute('data-row-header', 'true');
  });

  it('should render without crashing even if column is undefined', async () => {
    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });

    expect(
      await screen.findByTestId('column-profile-table-container')
    ).toBeInTheDocument();
    expect(await screen.findByTestId('searchbar')).toBeInTheDocument();
  });

  it('search box should work as expected', async () => {
    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });

    const searchbox = await screen.findByTestId('searchbar');

    expect(searchbox).toBeInTheDocument();

    await act(async () => {
      fireEvent.change(searchbox, { target: { value: 'test' } });
    });

    expect(searchbox).toHaveValue('test');

    await act(async () => {
      fireEvent.change(searchbox, { target: { value: '' } });
    });

    expect(searchbox).toHaveValue('');
  });

  it('should render ErrorPlaceHolder when ViewDataProfile permission is false', async () => {
    (useTableProfiler as jest.Mock).mockReturnValueOnce({
      tableProfiler: MOCK_TABLE,
      permissions: {
        EditAll: false,
        ViewDataProfile: false,
        ViewAll: false,
      },
      isTestsLoading: false,
      isProfilerDataLoading: false,
      overallSummary: [],
      isProfilingEnabled: true,
      testCaseSummary: {},
    });

    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });

    expect(
      await screen.findByTestId(
        /(no-data|permission-error|search-error|create-error|assign-error)-placeholder/
      )
    ).toBeInTheDocument();
  });

  it('should render NoProfilerBanner when profiling is disabled', async () => {
    (useTableProfiler as jest.Mock).mockReturnValueOnce({
      tableProfiler: MOCK_TABLE,
      permissions: { ViewDataProfile: true, ViewAll: true },
      isTestsLoading: false,
      isProfilerDataLoading: false,
      overallSummary: [],
      isProfilingEnabled: false,
      testCaseSummary: {},
    });

    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });

    expect(await screen.findByText('NoProfilerBanner')).toBeInTheDocument();
  });

  it('should not render NoProfilerBanner when profiling is enabled', async () => {
    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });

    expect(screen.queryByText('NoProfilerBanner')).not.toBeInTheDocument();
  });

  it('should render SummaryCardV1 for each overallSummary item', async () => {
    (useTableProfiler as jest.Mock).mockReturnValueOnce({
      tableProfiler: MOCK_TABLE,
      permissions: { ViewDataProfile: true, ViewAll: true },
      isTestsLoading: false,
      isProfilerDataLoading: false,
      overallSummary: [
        { title: 'Total', value: 100, icon: null },
        { title: 'Success', value: 80, icon: null },
      ],
      isProfilingEnabled: true,
      testCaseSummary: {},
    });

    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });

    const summaryCards = await screen.findAllByTestId('summary-card-v1');

    expect(summaryCards).toHaveLength(2);
  });

  it('should render SingleColumnProfile when activeColumnFqn is in the URL', async () => {
    const useCustomLocation = jest.requireMock(
      '../../../../../hooks/useCustomLocation/useCustomLocation'
    ).default;
    useCustomLocation.mockReturnValueOnce({
      search: '?activeColumnFqn=test.table.column',
      pathname: '/test',
    });

    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });

    expect(await screen.findByText('SingleColumnProfile')).toBeInTheDocument();
  });

  it('should call getTableColumnsByFQN when tableFqn is available', async () => {
    const { getTableColumnsByFQN } = jest.requireMock(
      '../../../../../rest/tableAPI'
    );
    const { useFqn } = jest.requireMock('../../../../../hooks/useFqn');
    useFqn.mockReturnValueOnce({ fqn: 'test.table' });

    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });

    expect(getTableColumnsByFQN).toHaveBeenCalledWith('test.table', {
      limit: expect.any(Number),
      offset: 0,
      fields: expect.any(String),
    });
  });

  it('should sort every column on the server and return to page 1', async () => {
    const { getTableColumnsByFQN } = jest.requireMock(
      '../../../../../rest/tableAPI'
    );
    const { Table } = jest.requireMock('@openmetadata/ui-core-components');
    const NextPrevious = jest.requireMock(
      '../../../../common/NextPrevious/NextPrevious'
    );
    const { useFqn } = jest.requireMock('../../../../../hooks/useFqn');
    useFqn.mockReturnValue({ fqn: 'test.table' });
    getTableColumnsByFQN.mockResolvedValue({
      data: [{ name: 'c01', fullyQualifiedName: 'test.table.c01' }],
      paging: { total: 60 },
    });

    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });

    await act(async () => {
      NextPrevious.mock.calls.at(-1)[0].pagingHandler({ currentPage: 2 });
    });

    expect(getTableColumnsByFQN).toHaveBeenLastCalledWith(
      'test.table',
      expect.objectContaining({ offset: 15 })
    );

    await act(async () => {
      Table.mock.calls.at(-1)[0].onSortChange({
        column: 'nullProportion',
        direction: 'descending',
      });
    });

    expect(getTableColumnsByFQN).toHaveBeenLastCalledWith('test.table', {
      limit: 15,
      offset: 0,
      fields: expect.any(String),
      sortBy: 'nullProportion',
      sortOrder: 'desc',
    });
  });

  it('should ignore a superseded response that arrives after a newer one', async () => {
    const { getTableColumnsByFQN } = jest.requireMock(
      '../../../../../rest/tableAPI'
    );
    const { Table } = jest.requireMock('@openmetadata/ui-core-components');
    const { useFqn } = jest.requireMock('../../../../../hooks/useFqn');
    useFqn.mockReturnValue({ fqn: 'test.table' });
    let resolveAscending: (value: unknown) => void = jest.fn();
    getTableColumnsByFQN
      .mockResolvedValueOnce({ data: [], paging: { total: 0 } })
      .mockReturnValueOnce(
        new Promise((resolve) => {
          resolveAscending = resolve;
        })
      )
      .mockResolvedValueOnce({
        data: [{ name: 'newest', fullyQualifiedName: 'test.table.newest' }],
        paging: { total: 1 },
      });

    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });
    await act(async () => {
      Table.mock.calls.at(-1)[0].onSortChange({
        column: 'nullProportion',
        direction: 'ascending',
      });
    });
    await act(async () => {
      Table.mock.calls.at(-1)[0].onSortChange({
        column: 'nullProportion',
        direction: 'descending',
      });
    });
    await act(async () => {
      resolveAscending({
        data: [{ name: 'stale', fullyQualifiedName: 'test.table.stale' }],
        paging: { total: 1 },
      });
    });

    expect(await screen.findByText('newest')).toBeInTheDocument();
    expect(screen.queryByText('stale')).not.toBeInTheDocument();
  });
});

describe('ColumnProfileTable proportion column renders', () => {
  const proportionColumnCases: {
    field: 'nullProportion' | 'uniqueProportion' | 'distinctProportion';
    testId: string;
  }[] = [
    { field: 'nullProportion', testId: 'null-col' },
    { field: 'uniqueProportion', testId: 'unique-col' },
    { field: 'distinctProportion', testId: 'distinct-col' },
  ];

  const renderWithProfileData = async (
    profileOverrides: Record<string, number | null>
  ) => {
    const { getTableColumnsByFQN } = jest.requireMock(
      '../../../../../rest/tableAPI'
    );
    const { useFqn } = jest.requireMock('../../../../../hooks/useFqn');
    useFqn.mockReturnValue({ fqn: 'test.table' });
    getTableColumnsByFQN.mockResolvedValueOnce({
      data: [
        {
          name: 'test_col',
          fullyQualifiedName: 'test.table.test_col',
          dataType: 'VARCHAR',
          dataTypeDisplay: 'varchar',
          profile: profileOverrides,
        },
      ],
      paging: { total: 1 },
    });

    await act(async () => {
      render(<ColumnProfileTable />, { wrapper: MemoryRouter });
    });
  };

  beforeEach(() => {
    cleanup();
  });

  it.each(proportionColumnCases)(
    'should show "0%" instead of "--" when $field is 0',
    async ({ field }) => {
      await renderWithProfileData({ [field]: 0 });

      expect(screen.getByText('0%')).toBeInTheDocument();
    }
  );

  it.each(proportionColumnCases)(
    'should show "--" when $field is null',
    async ({ field }) => {
      await renderWithProfileData({ [field]: null });

      const dashes = screen.getAllByText('--');

      expect(dashes.length).toBeGreaterThan(0);
    }
  );

  it.each(proportionColumnCases)(
    'should show correct percentage for a normal value when $field is 0.5',
    async ({ field }) => {
      await renderWithProfileData({ [field]: 0.5 });

      expect(screen.getByText('50%')).toBeInTheDocument();
    }
  );

  it.each(proportionColumnCases)(
    'should not round small values ($field = 0.001) to 0%',
    async ({ field }) => {
      await renderWithProfileData({ [field]: 0.001 });

      expect(screen.getByText('0.1%')).toBeInTheDocument();
    }
  );
});
