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
import { MemoryRouter } from 'react-router-dom';
import { act } from 'react-test-renderer';
import { DataInsightChartType } from '../../generated/dataInsight/dataInsightChartResult';
import { DataInsightTabs } from '../../interface/data-insight.interface';
import { getAggregateChartData } from '../../rest/DataInsightAPI';
import { showErrorToast } from '../../utils/ToastUtils';
import DataInsightSummary from './DataInsightSummary';

let activeTab = DataInsightTabs.DATA_ASSETS;

const mockFilter = {
  startTs: 1667952000000,
  endTs: 1668000248671,
};

const mockScrollFunction = jest.fn();

jest.mock('react-router-dom', () => ({
  Link: jest
    .fn()
    .mockImplementation(({ children, ...rest }) => <a {...rest}>{children}</a>),
  useParams: jest.fn().mockImplementation(() => ({
    tab: activeTab,
  })),
}));

jest.mock('../../rest/DataInsightAPI', () => ({
  ...jest.requireActual('../../rest/DataInsightAPI'),
  getAggregateChartData: jest.fn().mockImplementation(() => Promise.resolve()),
  // Left real, its request fails with a network error that can land in a later
  // test and toast there.
  getMultiChartsPreviewByName: jest.fn().mockResolvedValue({}),
}));

jest.mock('../../rest/teamsAPI', () => ({
  getTeamByName: jest.fn().mockResolvedValue({}),
}));

jest.mock('../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const rejectMostActiveUsers = (error: unknown) =>
  (getAggregateChartData as jest.Mock).mockImplementation(
    ({ dataInsightChartName }) =>
      dataInsightChartName === DataInsightChartType.MostActiveUsers
        ? Promise.reject(error)
        : Promise.resolve()
  );

const renderAppAnalytics = async () => {
  activeTab = DataInsightTabs.APP_ANALYTICS;
  await act(async () => {
    render(
      <DataInsightSummary
        chartFilter={mockFilter}
        onScrollToChart={mockScrollFunction}
      />,
      { wrapper: MemoryRouter }
    );
  });
};

describe('Test DataInsightSummary Component', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('Should render the overview data', async () => {
    await act(async () => {
      render(
        <DataInsightSummary
          chartFilter={mockFilter}
          onScrollToChart={mockScrollFunction}
        />,
        { wrapper: MemoryRouter }
      );
    });

    const summaryCard = screen.getByTestId('summary-card');

    expect(summaryCard).toBeInTheDocument();
  });

  it('Should render only the data assets summary', async () => {
    await act(async () => {
      render(
        <DataInsightSummary
          chartFilter={mockFilter}
          onScrollToChart={mockScrollFunction}
        />,
        { wrapper: MemoryRouter }
      );
    });

    const dataAssetSummary = await screen.findAllByTestId(
      'data-assets-summary'
    );

    expect(dataAssetSummary).toHaveLength(4);

    // should not render the app analytics summary
    expect(screen.queryByTestId('app-analytics-summary')).toBeNull();
  });

  it('Should render only the app analytics summary', async () => {
    activeTab = DataInsightTabs.APP_ANALYTICS;

    await act(async () => {
      render(
        <DataInsightSummary
          chartFilter={mockFilter}
          onScrollToChart={mockScrollFunction}
        />,
        { wrapper: MemoryRouter }
      );
    });

    const appAnalyticsSummary = await screen.findAllByTestId(
      'app-analytics-summary'
    );

    expect(appAnalyticsSummary).toHaveLength(2);

    // should not render the data assets summary
    expect(screen.queryByTestId('data-assets-summary')).toBeNull();
  });

  it('does not toast when the most active users chart is refused', async () => {
    const refusal = { response: { status: 403, data: { message: 'refused' } } };
    rejectMostActiveUsers(refusal);

    await renderAppAnalytics();

    expect(getAggregateChartData).toHaveBeenCalledWith(
      expect.objectContaining({
        dataInsightChartName: DataInsightChartType.MostActiveUsers,
      })
    );
    expect(showErrorToast).not.toHaveBeenCalled();
  });

  it('still toasts other most active users failures', async () => {
    const failure = { response: { status: 500, data: { message: 'boom' } } };
    rejectMostActiveUsers(failure);

    await renderAppAnalytics();

    expect(showErrorToast).toHaveBeenCalledWith(failure);
  });
});
