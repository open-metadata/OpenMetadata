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

import { render, screen } from '@testing-library/react';
import { act } from 'react';
import { useLocation } from 'react-router-dom';
import {
  getSystemProfileList,
  getTableProfilesList,
} from '../../../../../rest/tableAPI';
import { showErrorToast } from '../../../../../utils/ToastUtils';
import ProfilerDetailsCard from '../../ProfilerDetailsCard/ProfilerDetailsCard';
import TableProfilerChart from './TableProfilerChart';

import { Table, TableType } from '../../../../../generated/entity/data/table';

const MOCK_START_TS = 1640995200000;
const MOCK_END_TS = 1641081600000;

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useNavigate: jest.fn().mockReturnValue(jest.fn()),
  useParams: jest.fn().mockReturnValue({ fqn: 'testFQN' }),
  useLocation: jest.fn().mockReturnValue({
    hash: '',
    key: 'default',
    pathname: '/test-path',
    search: '',
    state: null,
  }),
}));

jest.mock('../../../../../rest/tableAPI');
jest.mock('../../ProfilerLatestValue/ProfilerLatestValue', () => {
  return jest.fn().mockImplementation(() => <div>ProfilerLatestValue</div>);
});
jest.mock('../../ProfilerDetailsCard/ProfilerDetailsCard', () => {
  return jest.fn().mockImplementation(() => <div>ProfilerDetailsCard</div>);
});
jest.mock('../../../../Visualisations/Chart/CustomBarChart', () => {
  return jest.fn().mockImplementation(() => <div>CustomBarChart</div>);
});
jest.mock('../../../../PageHeader/PageHeader.component', () => {
  return jest.fn().mockImplementation(() => <div>PageHeader</div>);
});
jest.mock('../../../../common/DatePickerMenu/DatePickerMenu.component', () => {
  return jest.fn().mockImplementation(() => <div>DatePickerMenu</div>);
});
jest.mock('../NoProfilerBanner/NoProfilerBanner.component', () => {
  return jest.fn().mockImplementation(() => <div>NoProfilerBanner</div>);
});
jest.mock('../../../../common/SummaryCard/SummaryCard.component', () => {
  return {
    SummaryCard: jest.fn().mockImplementation(() => <div>SummaryCard</div>),
  };
});
jest.mock('../../../../../constants/profiler.constant', () => ({
  DEFAULT_RANGE_DATA: {
    startTs: 1640995200000,
    endTs: 1641081600000,
  },
  INITIAL_OPERATION_METRIC_VALUE: {},
  INITIAL_ROW_METRIC_VALUE: {},
}));
jest.mock('../TableProfilerProvider', () => ({
  useTableProfiler: jest.fn().mockReturnValue({
    isProfilerDataLoading: false,
    permissions: {
      EditAll: true,
      EditDataProfile: true,
      ViewDataProfile: true,
      ViewAll: true,
    },
    isTableDeleted: false,
  }),
}));

jest.mock('../../../../../rest/tableAPI', () => ({
  getSystemProfileList: jest
    .fn()
    .mockResolvedValue({ data: [{ timestamp: Date.now() }] }),
  getTableProfilesList: jest.fn().mockResolvedValue({ data: [] }),
}));

jest.mock('../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('../../../../../utils/RouterUtils', () => ({
  getAddDataQualityTableTestPath: jest.fn(),
}));

jest.mock('../../../../common/TabsLabel/TabsLabel.component', () => {
  return jest.fn().mockImplementation(() => <div>TabsLabel</div>);
});

jest.mock('../CustomMetricGraphs/CustomMetricGraphs.component', () => {
  return jest.fn().mockImplementation(() => <div>CustomMetricGraphs</div>);
});

jest.mock('../../../../../hoc/LimitWrapper', () => {
  return jest.fn().mockImplementation(({ children }) => <div>{children}</div>);
});

jest.mock('../../../../../utils/DocumentationLinksClassBase', () => {
  return {
    getDocsURLS: jest.fn().mockImplementation(() => ({
      DATA_QUALITY_PROFILER_WORKFLOW_DOCS: 'test-docs-link',
    })),
  };
});
// LocalUtil and LocalUtilClassBase import each other; mocking the latter keeps
// requireActual below from reading LocalUtil's exports mid-initialization.
jest.mock('../../../../../utils/i18next/LocalUtilClassBase');

jest.mock('../../../../../utils/i18next/LocalUtil', () => ({
  ...jest.requireActual('../../../../../utils/i18next/LocalUtil'),
  Transi18next: jest
    .fn()
    .mockImplementation(({ i18nKey }) => <div>{i18nKey}</div>),
}));

jest.mock('../../../../../utils/TableProfilerUtils', () => ({
  calculateSystemMetrics: jest.fn().mockReturnValue({
    operationMetrics: { information: [], data: [] },
    operationDateMetrics: { information: [], data: [] },
  }),
  calculateRowCountMetrics: jest
    .fn()
    .mockReturnValue({ information: [], data: [] }),
  calculateCustomMetrics: jest
    .fn()
    .mockReturnValue({ customMetrics: [], tableCustomMetricsProfiling: [] }),
}));

jest.mock('../../../../../hooks/useFqn', () => ({
  useFqn: jest.fn().mockReturnValue({ fqn: 'testFQN' }),
}));

jest.mock('../../ProfilerStateWrapper/ProfilerStateWrapper.component', () => ({
  __esModule: true,
  default: jest
    .fn()
    .mockImplementation(
      ({ children, dataTestId, profilerLatestValueProps }) => (
        <div data-testid={dataTestId}>
          {profilerLatestValueProps && <div>ProfilerLatestValue</div>}
          {children}
        </div>
      )
    ),
}));

describe('TableProfilerChart component test', () => {
  it('keeps row profiles and recorded scope without unsupported system metrics', async () => {
    (getSystemProfileList as jest.Mock).mockClear();
    (getTableProfilesList as jest.Mock).mockResolvedValueOnce({
      data: [
        {
          timestamp: MOCK_START_TS,
          rowCount: 2,
          executionSource: {
            databaseName: 'demo_project',
            schemaName: 'demo_dataset',
            tableName: 'events_20260101',
          },
        },
      ],
    });
    await act(async () => {
      render(
        <TableProfilerChart
          tableDetails={{ tableType: TableType.Sharded } as Table}
        />
      );
    });

    expect(
      screen.queryByText('message.sharding-system-metrics-unsupported')
    ).not.toBeInTheDocument();
    expect(screen.getByTestId('row-metrics')).toBeInTheDocument();
    expect(screen.queryByTestId('operation-metrics')).not.toBeInTheDocument();
    expect(screen.getByText(/events_20260101/)).toBeInTheDocument();
    expect(getSystemProfileList).not.toHaveBeenCalled();
  });

  it('Component should render', async () => {
    const mockGetSystemProfileList = getSystemProfileList as jest.Mock;
    const mockGetTableProfilesList = getTableProfilesList as jest.Mock;

    render(<TableProfilerChart />);

    const containers = await screen.findAllByTestId(
      'table-profiler-chart-container'
    );

    expect(containers.length).toBeGreaterThan(0);
    expect(await screen.findByTestId('row-metrics')).toBeInTheDocument();
    expect(await screen.findByTestId('operation-metrics')).toBeInTheDocument();
    expect(await screen.findByText('ProfilerLatestValue')).toBeInTheDocument();
    expect(await screen.findByText('CustomBarChart')).toBeInTheDocument();
    expect(await screen.findByText('ProfilerDetailsCard')).toBeInTheDocument();
    expect(await screen.findByText('CustomMetricGraphs')).toBeInTheDocument();
    expect(mockGetSystemProfileList.mock.instances).toHaveLength(1);
    expect(mockGetTableProfilesList.mock.instances).toHaveLength(1);
  });

  it('Api call should done as per proper data', async () => {
    const mockGetSystemProfileList = getSystemProfileList as jest.Mock;
    const mockGetTableProfilesList = getTableProfilesList as jest.Mock;
    await act(async () => {
      render(<TableProfilerChart />);
    });

    // API should be call once
    expect(mockGetSystemProfileList.mock.instances).toHaveLength(1);
    expect(mockGetTableProfilesList.mock.instances).toHaveLength(1);
    // API should be call with FQN value
    expect(mockGetSystemProfileList.mock.calls[0][0]).toEqual('testFQN');
    expect(mockGetTableProfilesList.mock.calls[0][0]).toEqual('testFQN');
    // API should be call with proper Param value
    expect(mockGetSystemProfileList.mock.calls[0][1]).toEqual({
      endTs: MOCK_END_TS,
      startTs: MOCK_START_TS,
    });
    expect(mockGetTableProfilesList.mock.calls[0][1]).toEqual({
      endTs: MOCK_END_TS,
      startTs: MOCK_START_TS,
    });
  });

  it('If TimeRange change API should be call accordingly', async () => {
    const mockGetSystemProfileList = getSystemProfileList as jest.Mock;
    const mockGetTableProfilesList = getTableProfilesList as jest.Mock;

    await act(async () => {
      render(<TableProfilerChart />);
    });

    // API should be call with proper Param value
    expect(mockGetSystemProfileList.mock.calls[0][1]).toEqual({
      endTs: MOCK_END_TS,
      startTs: MOCK_START_TS,
    });
    expect(mockGetTableProfilesList.mock.calls[0][1]).toEqual({
      endTs: MOCK_END_TS,
      startTs: MOCK_START_TS,
    });
  });

  it.each([
    [
      'returns no system metrics',
      () => Promise.resolve({ data: [], paging: { total: 0 } }),
    ],
    ['fails', () => Promise.reject(new Error('request failed'))],
  ])(
    'hides Volume Change when the new date range %s',
    async (_, nextResponse) => {
      const mockUseLocation = jest.mocked(useLocation);
      const defaultLocation = mockUseLocation();
      jest
        .mocked(getSystemProfileList)
        .mockResolvedValueOnce({
          data: [{ timestamp: MOCK_START_TS }],
          paging: { total: 1 },
        })
        .mockImplementationOnce(nextResponse);

      const { rerender } = render(<TableProfilerChart />);

      expect(
        await screen.findByTestId('operation-metrics')
      ).toBeInTheDocument();

      mockUseLocation.mockReturnValue({
        ...defaultLocation,
        search: `?startTs=${MOCK_END_TS}&endTs=${MOCK_END_TS + 1}`,
      });
      await act(async () => {
        rerender(<TableProfilerChart />);
      });

      expect(getSystemProfileList).toHaveBeenLastCalledWith('testFQN', {
        startTs: MOCK_END_TS,
        endTs: MOCK_END_TS + 1,
      });
      expect(screen.queryByTestId('operation-metrics')).not.toBeInTheDocument();

      mockUseLocation.mockReturnValue(defaultLocation);
    }
  );

  it('ignores slower table and system profile responses for the previous date range', async () => {
    const mockUseLocation = jest.mocked(useLocation);
    const defaultLocation = mockUseLocation();
    const profileFrom = (tableName: string) => ({
      data: [
        {
          timestamp: MOCK_START_TS,
          rowCount: 2,
          executionSource: {
            databaseName: 'db',
            schemaName: 'schema',
            tableName,
          },
        },
      ],
      paging: { total: 1 },
    });
    let resolvePreviousTableProfile: (value: unknown) => void = jest.fn();
    let resolvePreviousSystemProfile: (value: unknown) => void = jest.fn();
    jest
      .mocked(getTableProfilesList)
      .mockImplementationOnce(
        () =>
          new Promise(
            (resolve) =>
              (resolvePreviousTableProfile = resolve as (
                value: unknown
              ) => void)
          )
      )
      .mockResolvedValueOnce(profileFrom('current_range_source'));
    jest
      .mocked(getSystemProfileList)
      .mockImplementationOnce(
        () =>
          new Promise(
            (resolve) =>
              (resolvePreviousSystemProfile = resolve as (
                value: unknown
              ) => void)
          )
      )
      .mockResolvedValueOnce({ data: [], paging: { total: 0 } });

    const { rerender } = render(<TableProfilerChart />);

    mockUseLocation.mockReturnValue({
      ...defaultLocation,
      search: `?startTs=${MOCK_END_TS}&endTs=${MOCK_END_TS + 1}`,
    });
    await act(async () => {
      rerender(<TableProfilerChart />);
    });

    expect(
      await screen.findByText(/db.schema.current_range_source/)
    ).toBeInTheDocument();

    await act(async () => {
      resolvePreviousTableProfile(profileFrom('previous_range_source'));
      resolvePreviousSystemProfile({
        data: [{ timestamp: MOCK_START_TS }],
        paging: { total: 1 },
      });
    });

    expect(
      screen.getByText(/db.schema.current_range_source/)
    ).toBeInTheDocument();
    expect(
      screen.queryByText(/db.schema.previous_range_source/)
    ).not.toBeInTheDocument();
    expect(screen.queryByTestId('operation-metrics')).not.toBeInTheDocument();

    mockUseLocation.mockReturnValue(defaultLocation);
  });

  it('keeps loading and shows no toast when the previous date range requests fail after a range change', async () => {
    const mockUseLocation = jest.mocked(useLocation);
    const defaultLocation = mockUseLocation();
    const isRowCountLoading = () =>
      jest.mocked(ProfilerDetailsCard).mock.lastCall?.[0].isLoading;
    const held = <T,>() => {
      let settle: {
        resolve: (value: T) => void;
        reject: (reason: unknown) => void;
      } = {
        resolve: jest.fn(),
        reject: jest.fn(),
      };
      const promise = new Promise<T>((resolve, reject) => {
        settle = { resolve, reject };
      });

      return { promise, settle: () => settle };
    };
    const previousTable = held<unknown>();
    const previousSystem = held<unknown>();
    const currentTable = held<unknown>();
    jest
      .mocked(getTableProfilesList)
      .mockImplementationOnce(() => previousTable.promise as never)
      .mockImplementationOnce(() => currentTable.promise as never);
    jest
      .mocked(getSystemProfileList)
      .mockImplementationOnce(() => previousSystem.promise as never)
      .mockResolvedValueOnce({ data: [], paging: { total: 0 } });
    jest.mocked(showErrorToast).mockClear();

    const { rerender } = render(<TableProfilerChart />);

    mockUseLocation.mockReturnValue({
      ...defaultLocation,
      search: `?startTs=${MOCK_END_TS}&endTs=${MOCK_END_TS + 1}`,
    });
    await act(async () => {
      rerender(<TableProfilerChart />);
    });

    await act(async () => {
      previousTable.settle().reject(new Error('Previous range failed'));
      previousSystem.settle().reject(new Error('Previous range failed'));
    });

    expect(showErrorToast).not.toHaveBeenCalled();
    expect(isRowCountLoading()).toBe(true);

    await act(async () => {
      currentTable.settle().resolve({ data: [], paging: { total: 0 } });
    });

    expect(isRowCountLoading()).toBe(false);

    mockUseLocation.mockReturnValue(defaultLocation);
  });
});

it.each([TableType.Regular, TableType.Sharded])(
  'shows missing profile provenance only for sharded tables (%s)',
  async (tableType) => {
    jest.mocked(getTableProfilesList).mockResolvedValueOnce({
      data: [{ timestamp: MOCK_START_TS, rowCount: 2 }],
      paging: { total: 1 },
    });
    await act(async () => {
      render(<TableProfilerChart tableDetails={{ tableType } as Table} />);
    });

    expect(screen.getByTestId('row-metrics')).toBeInTheDocument();

    if (tableType === TableType.Sharded) {
      expect(
        screen.getByText(/message.execution-source-unavailable/)
      ).toBeInTheDocument();
    } else {
      expect(
        screen.queryByText(/message.execution-source-unavailable/)
      ).not.toBeInTheDocument();
    }
  }
);
