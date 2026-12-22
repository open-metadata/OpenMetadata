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
import { act, render, screen } from '@testing-library/react';
import { ChartFilter } from '../../interface/data-insight.interface';
import { getAggregateChartData } from '../../rest/DataInsightAPI';
import TopViewEntities from './TopViewEntities';

jest.mock('../../rest/DataInsightAPI', () => ({
  getAggregateChartData: jest.fn().mockResolvedValue({ data: [] }),
}));

jest.mock('../common/Table/TableV2', () =>
  jest.fn().mockImplementation(({ locale }) => <div>{locale?.emptyText}</div>)
);

jest.mock('../common/PopOverCard/UserPopOverCard', () =>
  jest.fn().mockReturnValue(<div />)
);

const filter = { startTs: 1, endTs: 2 } as ChartFilter;

const renderChart = () =>
  act(async () => {
    render(<TopViewEntities chartFilter={filter} />);
  });

describe('TopViewEntities', () => {
  it('says the chart is not available for the role when the request is refused', async () => {
    (getAggregateChartData as jest.Mock).mockRejectedValueOnce({
      response: { status: 403 },
    });
    await renderChart();

    expect(
      screen.getByTestId('chart-not-available-placeholder')
    ).toBeInTheDocument();
    expect(
      screen.getByText('message.chart-not-available-for-your-role')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('no-data-placeholder')).not.toBeInTheDocument();
  });

  it('keeps the no data panel for a readable chart without data', async () => {
    (getAggregateChartData as jest.Mock).mockResolvedValueOnce({ data: [] });
    await renderChart();

    expect(screen.getByTestId('no-data-placeholder')).toBeInTheDocument();
    expect(
      screen.queryByTestId('chart-not-available-placeholder')
    ).not.toBeInTheDocument();
  });

  it('keeps the no data panel when the request fails for another reason', async () => {
    (getAggregateChartData as jest.Mock).mockRejectedValueOnce({
      response: { status: 500 },
    });
    await renderChart();

    expect(screen.getByTestId('no-data-placeholder')).toBeInTheDocument();
    expect(
      screen.queryByTestId('chart-not-available-placeholder')
    ).not.toBeInTheDocument();
  });
});
