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
  ChartSeries,
  LineChart,
} from '@openmetadata/ui-core-components/charts';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { ComponentProps } from 'react';
import { MemoryRouter } from 'react-router-dom';
import {
  DEFAULT_CHART_OPACITY,
  HOVER_CHART_OPACITY,
} from '../../constants/constants';
import { SystemChartType } from '../../enums/DataInsight.enum';
import {
  DataInsightCustomChartResult,
  getChartPreviewByName,
} from '../../rest/DataInsightAPI';
import { DataInsightChartCard } from './DataInsightChartCard';
import { useDataInsightProvider } from './DataInsightProvider/DataInsightProvider';

jest.mock('./DataInsightProvider/DataInsightProvider', () => ({
  useDataInsightProvider: jest.fn().mockReturnValue({
    chartFilter: { startTs: 1, endTs: 2 },
    selectedDaysFilter: 7,
    kpi: { isLoading: false, data: [] },
    entitiesSummary: {},
  }),
}));

const mockChartResult: DataInsightCustomChartResult = {
  results: [
    { day: 1, group: 'table', count: 9, term: '' },
    { day: 1, group: 'topic', count: 5, term: '' },
    { day: 2, group: 'table', count: 10, term: '' },
    { day: 2, group: 'topic', count: 6, term: '' },
  ],
};

jest.mock('../../rest/DataInsightAPI', () => ({
  getChartPreviewByName: jest
    .fn()
    .mockImplementation(() => Promise.resolve(mockChartResult)),
}));

jest.mock('../../utils/SearchClassBase', () => ({
  __esModule: true,
  default: {
    getTabsInfo: jest.fn().mockReturnValue({ table: { path: 'tables' } }),
  },
}));

jest.mock('../common/SearchBarComponent/SearchBar.component', () =>
  jest
    .fn()
    .mockImplementation(({ onSearch }) => (
      <input
        aria-label="search"
        data-testid="searchbar"
        onChange={(e) => onSearch(e.target.value)}
      />
    ))
);

jest.mock('./DataInsightProgressBar', () =>
  jest.fn().mockReturnValue(<div data-testid="progress-bar" />)
);

jest.mock('./EntitySummaryProgressBar.component', () =>
  jest
    .fn()
    .mockImplementation(({ entity, strokeColor, isActive }) => (
      <div
        data-active={String(isActive)}
        data-color={strokeColor}
        data-testid={'summary-' + entity}
      />
    ))
);

const props = {
  type: SystemChartType.TotalDataAssets,
  header: 'Total Data Assets',
  subHeader: 'sub header',
  totalAssets: mockChartResult,
};

const lastLineProps = () =>
  (LineChart as unknown as jest.Mock).mock.calls.at(-1)[0];

const renderCard = (
  cardProps: ComponentProps<typeof DataInsightChartCard> = props
) =>
  act(async () => {
    render(<DataInsightChartCard {...cardProps} />, {
      wrapper: MemoryRouter,
    });
  });

describe('DataInsightChartCard', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('draws the total-assets card from the shared series without a request', async () => {
    await renderCard();

    expect(getChartPreviewByName).not.toHaveBeenCalled();
    expect(lastLineProps().series).toHaveLength(2);
  });

  it('fetches only its own chart and absolute values, in parallel', async () => {
    let resolveOwn: (value: DataInsightCustomChartResult) => void = jest.fn();
    (getChartPreviewByName as jest.Mock).mockImplementationOnce(
      () => new Promise((resolve) => (resolveOwn = resolve))
    );

    render(
      <DataInsightChartCard
        {...props}
        type={SystemChartType.PercentageOfDataAssetWithOwner}
      />,
      { wrapper: MemoryRouter }
    );

    // Both requests are in flight before the first one settles.
    expect(
      (getChartPreviewByName as jest.Mock).mock.calls.map(([name]) => name)
    ).toEqual([
      SystemChartType.PercentageOfDataAssetWithOwner,
      SystemChartType.NumberOfDataAssetWithOwner,
    ]);

    await act(async () => resolveOwn(mockChartResult));
  });

  it('keeps a percentage card loading until the shared totals arrive', async () => {
    const ownerProps = {
      ...props,
      type: SystemChartType.PercentageOfDataAssetWithOwner,
    };
    let rerender: ReturnType<typeof render>['rerender'] = jest.fn();
    await act(async () => {
      ({ rerender } = render(
        <DataInsightChartCard {...ownerProps} totalAssets={undefined} />,
        { wrapper: MemoryRouter }
      ));
    });

    expect(screen.queryByTestId('progress-bar')).not.toBeInTheDocument();
    expect(screen.queryByTestId('no-data-placeholder')).not.toBeInTheDocument();

    rerender(<DataInsightChartCard {...ownerProps} />);

    expect(screen.getByTestId('progress-bar')).toBeInTheDocument();
  });

  it('shows the empty state, not a change, when the shared totals failed', async () => {
    await renderCard({
      ...props,
      type: SystemChartType.PercentageOfDataAssetWithOwner,
      totalAssets: null,
    });

    expect(screen.getByTestId('no-data-placeholder')).toBeInTheDocument();
    expect(screen.queryByTestId('progress-bar')).not.toBeInTheDocument();
  });

  it('says the card is not available for the role when its own chart is refused', async () => {
    (getChartPreviewByName as jest.Mock).mockRejectedValueOnce({
      response: { status: 403 },
    });
    await renderCard({
      ...props,
      type: SystemChartType.TotalDataAssetsByTier,
    });

    expect(
      screen.getByTestId('chart-not-available-placeholder')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('no-data-placeholder')).not.toBeInTheDocument();
  });

  it('says the card is not available for the role when the shared totals were refused', async () => {
    await renderCard({
      ...props,
      type: SystemChartType.PercentageOfDataAssetWithOwner,
      totalAssets: null,
      totalAssetsRefused: true,
    });

    expect(
      screen.getByTestId('chart-not-available-placeholder')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('no-data-placeholder')).not.toBeInTheDocument();
  });

  it('keeps the no data panel when a readable chart has no data', async () => {
    (getChartPreviewByName as jest.Mock).mockResolvedValueOnce({ results: [] });
    await renderCard({
      ...props,
      type: SystemChartType.TotalDataAssetsByTier,
    });

    expect(screen.getByTestId('no-data-placeholder')).toBeInTheDocument();
    expect(
      screen.queryByTestId('chart-not-available-placeholder')
    ).not.toBeInTheDocument();
  });

  it('keeps the newer data when an older request is refused after it', async () => {
    let rejectOlder: (reason: unknown) => void = jest.fn();
    (getChartPreviewByName as jest.Mock)
      .mockImplementationOnce(
        () => new Promise((_, reject) => (rejectOlder = reject))
      )
      .mockResolvedValueOnce(mockChartResult);
    const tierProps = { ...props, type: SystemChartType.TotalDataAssetsByTier };
    let rerender: ReturnType<typeof render>['rerender'] = jest.fn();
    await act(async () => {
      ({ rerender } = render(<DataInsightChartCard {...tierProps} />, {
        wrapper: MemoryRouter,
      }));
    });
    (useDataInsightProvider as jest.Mock).mockReturnValue({
      chartFilter: { startTs: 3, endTs: 4 },
      selectedDaysFilter: 7,
      kpi: { isLoading: false, data: [] },
      entitiesSummary: {},
    });
    await act(async () => {
      rerender(<DataInsightChartCard {...tierProps} />);
    });
    await act(async () => rejectOlder({ response: { status: 403 } }));

    expect(
      screen.queryByTestId('chart-not-available-placeholder')
    ).not.toBeInTheDocument();
    expect(screen.queryByTestId('no-data-placeholder')).not.toBeInTheDocument();
    expect(lastLineProps().series).toHaveLength(2);
  });

  it('draws one line per entity, colours matching the side panel', async () => {
    await renderCard();

    const { series, xKey } = lastLineProps();

    expect(xKey).toBe('day');
    expect(series.map((s: ChartSeries) => s.key)).toEqual(['table', 'topic']);
    expect(screen.getByTestId('summary-Table')).toHaveAttribute(
      'data-color',
      series[0].color
    );
    expect(screen.getByTestId('summary-Topic')).toHaveAttribute(
      'data-color',
      series[1].color
    );
  });

  it('toggles a line from the side panel and clears it', async () => {
    await renderCard();
    fireEvent.click(screen.getByTestId('summary-Topic'));

    expect(lastLineProps().series.map((s: ChartSeries) => s.key)).toEqual([
      'topic',
    ]);

    fireEvent.click(screen.getByText('label.clear'));

    expect(lastLineProps().series).toHaveLength(2);
  });

  it('dims the other lines while an entity is hovered', async () => {
    await renderCard();
    fireEvent.mouseEnter(
      screen.getByTestId('summary-Topic').parentElement as HTMLElement
    );

    expect(lastLineProps().series[0].seriesOption).toEqual({
      lineStyle: { opacity: HOVER_CHART_OPACITY },
    });
    expect(lastLineProps().series[1].seriesOption).toEqual({
      lineStyle: { opacity: DEFAULT_CHART_OPACITY },
    });
  });

  it('restores every line to full opacity when the hover ends', async () => {
    await renderCard();
    const row = screen.getByTestId('summary-Topic')
      .parentElement as HTMLElement;
    fireEvent.mouseEnter(row);
    fireEvent.mouseLeave(row);

    expect(
      lastLineProps().series.map((s: ChartSeries) => s.seriesOption)
    ).toEqual([
      { lineStyle: { opacity: DEFAULT_CHART_OPACITY } },
      { lineStyle: { opacity: DEFAULT_CHART_OPACITY } },
    ]);
  });

  it('keeps colours when a search hides entities', async () => {
    await renderCard();
    const topicColour = lastLineProps().series[1].color;
    fireEvent.change(screen.getByTestId('searchbar'), {
      target: { value: 'top' },
    });

    expect(lastLineProps().series).toEqual([
      expect.objectContaining({ key: 'topic', color: topicColour }),
    ]);
  });

  it('formats percentage cards with % on the y axis', async () => {
    await renderCard({
      ...props,
      type: SystemChartType.PercentageOfDataAssetWithOwner,
    });

    expect(lastLineProps().yAxis.formatter(40)).toBe('40%');
  });
});
