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
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { getAggregateChartData } from '../../rest/DataInsightAPI';
import { showErrorToast } from '../../utils/ToastUtils';
import TopViewEntities from './TopViewEntities';

const mockFilter = {
  startTs: 1667952000000,
  endTs: 1668000248671,
};

jest.mock('../../rest/DataInsightAPI', () => ({
  getAggregateChartData: jest.fn(),
}));

jest.mock('../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('../common/PopOverCard/UserPopOverCard', () =>
  jest.fn().mockImplementation(({ userName }) => <span>{userName}</span>)
);

const renderChart = () =>
  render(<TopViewEntities chartFilter={mockFilter} />, {
    wrapper: MemoryRouter,
  });

describe('TopViewEntities', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('shows the no-data panel when the chart is readable but empty', async () => {
    (getAggregateChartData as jest.Mock).mockResolvedValue({ data: [] });
    renderChart();

    expect(
      await screen.findByTestId('no-data-placeholder')
    ).toBeInTheDocument();
    expect(
      screen.queryByTestId('chart-refused-placeholder')
    ).not.toBeInTheDocument();
  });

  // #40585: a chart the API refuses for the caller must not look like an empty one.
  it('says the chart is not available when the API refuses it', async () => {
    (getAggregateChartData as jest.Mock).mockRejectedValue({
      response: { status: 403, data: { message: 'refused' } },
    });
    renderChart();

    expect(
      await screen.findByTestId('chart-refused-placeholder')
    ).toBeInTheDocument();
    expect(
      screen.getByText('message.no-permission-to-view')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('no-data-placeholder')).not.toBeInTheDocument();
    expect(showErrorToast).not.toHaveBeenCalled();
  });

  it('still reports any other failure', async () => {
    const error = { response: { status: 500, data: { message: 'boom' } } };
    (getAggregateChartData as jest.Mock).mockRejectedValue(error);
    renderChart();

    expect(
      await screen.findByTestId('no-data-placeholder')
    ).toBeInTheDocument();
    expect(showErrorToast).toHaveBeenCalledWith(error);
  });
});
