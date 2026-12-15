/*
 *  Copyright 2023 Collate.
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
  AreaChart,
  type CartesianChartProps,
} from '@openmetadata/ui-core-components/charts';
import { queryByAttribute, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { ReactNode } from 'react';
import { OperationPermission } from '../../../../../context/PermissionProvider/PermissionProvider.interface';
import { useTableProfiler } from '../TableProfilerProvider';
import CustomMetricGraphs from './CustomMetricGraphs.component';

type Row = Record<string, string | number | undefined>;
const areaCalls = () =>
  (
    AreaChart as unknown as jest.Mock<null, [CartesianChartProps<Row>]>
  ).mock.calls.map(([props]) => props);

const mockProps = {
  customMetricsGraphData: {
    CountOfFRAddress: [
      {
        CountOfFRAddress: 1387,
        formattedTimestamp: 'Dec 03, 11:54',
        timestamp: 1701584699297,
      },
      {
        CountOfFRAddress: 1402,
        formattedTimestamp: 'Dec 03, 11:55',
        timestamp: 1701584730652,
      },
    ],
    CountOfUSAddress: [],
  },
  isLoading: false,
  customMetrics: [
    {
      id: 'id1',
      name: 'CountOfFRAddress',
      expression:
        "SELECT COUNT(address_id) FROM dim_address WHERE country = 'FR'",
      updatedAt: 1701757494892,
      updatedBy: 'admin',
    },
    {
      id: 'id2',
      name: 'CountOfUSAddress',
      expression:
        "SELECT COUNT(address_id) FROM dim_address WHERE country = 'US'",
      updatedAt: 1701757494868,
      updatedBy: 'admin',
    },
  ],
};
jest.mock('../../../../../utils/DataInsightUtils', () => {
  return jest.fn().mockImplementation(() => {
    return <div>CustomTooltip</div>;
  });
});
jest.mock('../../../Profiler/ProfilerLatestValue/ProfilerLatestValue', () => {
  return jest.fn().mockImplementation(({ extra }: { extra?: ReactNode }) => (
    <div>
      ProfilerLatestValue
      {extra}
    </div>
  ));
});
jest.mock('../../../../common/DeleteWidget/DeleteEntityModal', () => {
  return jest.fn().mockImplementation(() => <div>DeleteEntityModal</div>);
});
const mockOnCustomMetricDrawerOpen = jest.fn();
const DEFAULT_PERMISSIONS = { EditAll: true, Delete: true };
let mockPermissions: Partial<OperationPermission> = DEFAULT_PERMISSIONS;
jest.mock('../TableProfilerProvider', () => {
  return {
    useTableProfiler: jest.fn().mockImplementation(() => ({
      permissions: mockPermissions,
      onCustomMetricUpdate: jest.fn(),
      onCustomMetricDrawerOpen: mockOnCustomMetricDrawerOpen,
    })),
  };
});

describe('CustomMetricGraphs', () => {
  it('should render component', async () => {
    render(<CustomMetricGraphs {...mockProps} />);
    const metric1 = mockProps.customMetrics[0].name;
    const metric2 = mockProps.customMetrics[1].name;

    expect(
      await screen.findByTestId('custom-metric-graph-container')
    ).toBeInTheDocument();
    expect(await screen.findByText(metric1)).toBeInTheDocument();
    expect(await screen.findByText(metric2)).toBeInTheDocument();
    expect(await screen.findAllByText(`ProfilerLatestValue`)).toHaveLength(2);
    expect(
      await screen.findAllByTestId('profiler-details-card-container')
    ).toHaveLength(2);
  });

  it('graph should visible when data is present', async () => {
    const { container } = render(<CustomMetricGraphs {...mockProps} />);
    const name = mockProps.customMetrics[0].name;
    const graph = queryByAttribute('id', container, `${name}-graph`);

    expect(graph).toBeInTheDocument();
  });

  it('draws each metric as one area series that scales to the data', async () => {
    render(<CustomMetricGraphs {...mockProps} />);
    const props = areaCalls().at(-1) as CartesianChartProps<Row>;

    expect(props.series).toEqual([
      { key: 'CountOfFRAddress', name: 'CountOfFRAddress' },
    ]);
    expect(props.xKey).toBe('formattedTimestamp');
    expect(props.yAxis).toEqual(
      expect.objectContaining({ min: 'dataMin', max: 'dataMax' })
    );
    expect(props.data).toBe(mockProps.customMetricsGraphData.CountOfFRAddress);
  });

  it('shows the timestamp and value in the tooltip', async () => {
    render(<CustomMetricGraphs {...mockProps} />);
    const props = areaCalls().at(-1) as CartesianChartProps<Row>;
    const row = mockProps.customMetricsGraphData.CountOfFRAddress[0];
    const content = props.tooltip?.render?.(
      [
        {
          seriesKey: 'CountOfFRAddress',
          name: 'CountOfFRAddress',
          value: 1387,
          color: '#100000',
          dataIndex: 0,
        },
      ],
      row
    );
    render(<>{content}</>);

    expect(screen.getByText('Count Of FR Address')).toBeInTheDocument();
  });

  it('should render no data placeholder, when there is no data', async () => {
    render(<CustomMetricGraphs {...mockProps} />);
    const errorPlaceHolder = await screen.findByTestId(
      /(no-data|permission-error|search-error|create-error|assign-error)-placeholder/
    );

    expect(errorPlaceHolder).toBeInTheDocument();
  });

  it('should not render menu icon if there is no permission', async () => {
    (useTableProfiler as jest.Mock).mockImplementationOnce(() => ({
      permissions: { EditAll: false, Delete: false },
    }));
    render(<CustomMetricGraphs {...mockProps} />);
    const name = mockProps.customMetrics[1].name;

    expect(await screen.findByText(name)).toBeInTheDocument();
  });

  it('Edit action opens the shared custom metric drawer with the metric', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    const [metric] = mockProps.customMetrics;
    render(<CustomMetricGraphs {...mockProps} />);

    await user.click(
      await screen.findByTestId(`${metric.name}-custom-metrics-menu`)
    );
    await user.click(
      await screen.findByRole('menuitemradio', { name: 'label.edit' })
    );

    expect(mockOnCustomMetricDrawerOpen).toHaveBeenCalledWith(false, metric);
  });

  it('Delete action', async () => {
    render(<CustomMetricGraphs {...mockProps} />);

    expect(
      await screen.findByTestId('custom-metric-graph-container')
    ).toBeInTheDocument();
  });

  describe('actions follow the operations the custom metric APIs check', () => {
    const [metric] = mockProps.customMetrics;

    afterEach(() => {
      mockPermissions = DEFAULT_PERMISSIONS;
    });

    it('hides the actions from a user who can delete the table but not edit its tests', async () => {
      mockPermissions = {
        Delete: true,
        EditTests: false,
        EditDataProfile: false,
      };
      render(<CustomMetricGraphs {...mockProps} />);

      expect(await screen.findByText(metric.name)).toBeInTheDocument();
      expect(
        screen.queryByTestId(`${metric.name}-custom-metrics-menu`)
      ).not.toBeInTheDocument();
    });

    it('lets a user with EditTests delete a metric without table Delete', async () => {
      mockPermissions = {
        Delete: false,
        EditTests: true,
        EditDataProfile: false,
      };
      const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
      render(<CustomMetricGraphs {...mockProps} />);

      await user.click(
        await screen.findByTestId(`${metric.name}-custom-metrics-menu`)
      );

      expect(
        await screen.findByRole('menuitemradio', { name: 'label.edit' })
      ).toHaveAttribute('aria-disabled', 'true');

      await user.click(
        screen.getByRole('menuitemradio', { name: 'label.delete' })
      );

      expect(await screen.findByTestId('delete-modal')).toBeInTheDocument();
    });
  });

  it("CustomMetric should be visible based on 'customMetrics' prop", async () => {
    render(
      <CustomMetricGraphs
        {...mockProps}
        customMetrics={[mockProps.customMetrics[0]]}
      />
    );
    const name = mockProps.customMetrics[0].name;
    const name2 = mockProps.customMetrics[1].name;

    expect(await screen.findByText(name)).toBeInTheDocument();
    expect(screen.queryByText(name2)).not.toBeInTheDocument();
  });
});

it('shows the recorded source for the hovered custom metric', () => {
  const first = mockProps.customMetricsGraphData.CountOfFRAddress[0];
  const latest = mockProps.customMetricsGraphData.CountOfFRAddress[1];
  render(
    <CustomMetricGraphs
      {...mockProps}
      isSharded
      profiles={[
        {
          timestamp: first.timestamp,
          executionSource: {
            databaseName: 'demo_db',
            schemaName: 'demo_schema',
            tableName: 'events_20260101',
          },
        },
        {
          timestamp: latest.timestamp,
          executionSource: {
            databaseName: 'demo_db',
            schemaName: 'demo_schema',
            tableName: 'events_20260102',
          },
        },
      ]}
    />
  );
  const content = areaCalls().at(-1)?.tooltip?.render?.([], first);
  render(<>{content}</>);

  expect(
    screen.getByText('demo_db.demo_schema.events_20260101')
  ).toBeInTheDocument();
  expect(
    screen.queryByText('demo_db.demo_schema.events_20260102')
  ).not.toBeInTheDocument();
});
