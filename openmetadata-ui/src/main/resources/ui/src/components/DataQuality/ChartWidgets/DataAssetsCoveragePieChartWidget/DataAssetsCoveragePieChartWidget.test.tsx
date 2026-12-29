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
import { screen } from '@testing-library/react';
import { parse } from 'qs';
import { act } from 'react';
import {
  fetchEmptyTableTestSuiteIds,
  fetchEntityCoveredWithDQ,
  fetchStaleTableTestSuiteIds,
  fetchTableCountInTestSuites,
  fetchTableCountWithTestSuite,
  fetchTotalEntityCount,
} from '../../../../rest/dataQualityDashboardAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import CustomPieChart from '../../../Visualisations/Chart/CustomPieChart.component';
import DataAssetsCoveragePieChartWidget from './DataAssetsCoveragePieChartWidget.component';

jest.mock('react-router-dom', () => {
  const actual =
    jest.requireActual<typeof import('react-router-dom')>('react-router-dom');
  const mockNavigate = jest.fn();

  return {
    ...actual,
    useNavigate: () => mockNavigate,
    __getMockNavigate: () => mockNavigate,
  };
});

jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('../../../../rest/dataQualityDashboardAPI', () => ({
  fetchEntityCoveredWithDQ: jest.fn().mockResolvedValue({ data: [] }),
  fetchTotalEntityCount: jest.fn().mockResolvedValue({ data: [] }),
  fetchTableCountWithTestSuite: jest.fn().mockResolvedValue({ data: [] }),
  fetchEmptyTableTestSuiteIds: jest.fn().mockResolvedValue([]),
  fetchStaleTableTestSuiteIds: jest.fn().mockResolvedValue([]),
  fetchTableCountInTestSuites: jest.fn().mockResolvedValue({ data: [] }),
}));

jest.mock('../../../../utils/ObservabilityRouterClassBase', () => ({
  __esModule: true,
  default: {
    getDataQualityPagePath: jest.fn((tab: string) => `/data-quality/${tab}`),
  },
}));

jest.mock('../../../Visualisations/Chart/CustomPieChart.component', () =>
  jest
    .fn()
    .mockImplementation(
      (props: { onSegmentClick?: (e: unknown, i: number) => void }) => (
        <div>
          <p>CustomPieChart.component</p>
          <button
            aria-label="Covered"
            data-testid="segment-covered"
            onClick={() =>
              props.onSegmentClick?.({ name: 'Covered', value: 1 }, 0)
            }
          />
          <button
            aria-label="Not run"
            data-testid="segment-not-run"
            onClick={() =>
              props.onSegmentClick?.({ name: 'Not run', value: 0 }, 1)
            }
          />
          <button
            aria-label="Not covered"
            data-testid="segment-not-covered"
            onClick={() =>
              props.onSegmentClick?.({ name: 'Not covered', value: 0 }, 2)
            }
          />
        </div>
      )
    )
);

const parseExploreUrl = (url: string) => {
  const [pathname, search] = url.split('?');

  return {
    pathname,
    quickFilter: JSON.parse(parse(search).quickFilter as string),
  };
};

describe('DataAssetsCoveragePieChartWidget', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('should render the component', async () => {
    renderWithQueryClient(<DataAssetsCoveragePieChartWidget />);

    expect(
      await screen.findByText('label.data-asset-plural-coverage')
    ).toBeInTheDocument();
    expect(
      await screen.findByText('CustomPieChart.component')
    ).toBeInTheDocument();
  });

  it('fetchEntityCoveredWithDQ & fetchTotalEntityCount should be called', async () => {
    renderWithQueryClient(<DataAssetsCoveragePieChartWidget />);

    await act(async () => {
      await Promise.resolve();
    });

    expect(fetchEntityCoveredWithDQ).toHaveBeenCalledTimes(1);
    expect(fetchTotalEntityCount).toHaveBeenCalledTimes(1);
  });

  it('fetchEntityCoveredWithDQ & fetchTotalEntityCount should be called with filter if provided via props', async () => {
    const filters = {
      tier: ['tier'],
      tags: ['tag1', 'tag2'],
      ownerFqn: 'ownerFqn',
    };
    renderWithQueryClient(
      <DataAssetsCoveragePieChartWidget chartFilter={filters} />
    );

    await act(async () => {
      await Promise.resolve();
    });

    expect(fetchEntityCoveredWithDQ).toHaveBeenCalledWith(filters, false);
    expect(fetchTotalEntityCount).toHaveBeenCalledWith(filters);
    expect(fetchTableCountWithTestSuite).toHaveBeenCalledWith(filters);
  });

  const mockTwoNotRunTables = (staleTableCount: string) => {
    (fetchEntityCoveredWithDQ as jest.Mock).mockResolvedValueOnce({
      data: [{ originEntityFQN: '3' }],
    });
    (fetchTotalEntityCount as jest.Mock).mockResolvedValueOnce({
      data: [{ fullyQualifiedName: '8' }],
    });
    (fetchTableCountWithTestSuite as jest.Mock).mockResolvedValueOnce({
      data: [{ fullyQualifiedName: '5' }],
    });
    (fetchStaleTableTestSuiteIds as jest.Mock).mockResolvedValueOnce([
      'stale-1',
      'stale-2',
    ]);
    (fetchTableCountInTestSuites as jest.Mock).mockResolvedValueOnce({
      data: [{ fullyQualifiedName: staleTableCount }],
    });
  };

  it('should list the Not run tables in Explore when their suites match the count', async () => {
    const navigate = jest.fn();
    mockTwoNotRunTables('2');

    renderWithQueryClient(
      <DataAssetsCoveragePieChartWidget
        chartFilter={{ startTs: 500, endTs: 900 }}
        navigate={navigate}
      />
    );

    const segmentNotRun = await screen.findByTestId('segment-not-run');
    await act(async () => {
      segmentNotRun.click();
    });

    const { pathname, quickFilter } = parseExploreUrl(
      navigate.mock.calls[0][0]
    );

    expect(fetchStaleTableTestSuiteIds).toHaveBeenCalledWith(500);
    expect(pathname).toBe('/explore/tables');
    expect(quickFilter.query.bool.must).toContainEqual({
      terms: { 'testSuite.id.keyword': ['stale-1', 'stale-2'] },
    });
  });

  it('should open Test Suites on Not run click when the tables cannot be listed exactly', async () => {
    const navigate = jest.fn();
    mockTwoNotRunTables('1');

    renderWithQueryClient(
      <DataAssetsCoveragePieChartWidget navigate={navigate} />
    );

    const segmentNotRun = await screen.findByTestId('segment-not-run');
    await act(async () => {
      segmentNotRun.click();
    });

    expect(navigate).toHaveBeenCalledWith('/data-quality/test-suites');
  });

  it('should open Test Suites on Not run click when nothing is stale', async () => {
    const navigate = jest.fn();

    renderWithQueryClient(
      <DataAssetsCoveragePieChartWidget navigate={navigate} />
    );

    const segmentNotRun = await screen.findByTestId('segment-not-run');
    await act(async () => {
      segmentNotRun.click();
    });

    expect(navigate).toHaveBeenCalledWith('/data-quality/test-suites');
  });

  it('should pass onSegmentClick to CustomPieChart and navigate to Test Suites on Covered click', async () => {
    const mockNavigate = (
      jest.requireMock('react-router-dom') as {
        __getMockNavigate: () => jest.Mock;
      }
    ).__getMockNavigate();

    renderWithQueryClient(<DataAssetsCoveragePieChartWidget />);

    await screen.findByText('CustomPieChart.component');

    expect(CustomPieChart).toHaveBeenCalledWith(
      expect.objectContaining({
        onSegmentClick: expect.any(Function),
      }),
      expect.anything()
    );

    const segmentCovered = await screen.findByTestId('segment-covered');
    await act(async () => {
      segmentCovered.click();
    });

    const { default: observabilityRouterMock } = jest.requireMock(
      '../../../../utils/ObservabilityRouterClassBase'
    ) as { default: { getDataQualityPagePath: jest.Mock } };

    expect(observabilityRouterMock.getDataQualityPagePath).toHaveBeenCalledWith(
      'test-suites'
    );
    expect(mockNavigate).toHaveBeenCalledWith('/data-quality/test-suites');
  });

  it('should navigate to Explore tables without a test suite, keeping dashboard filters, on Not covered click', async () => {
    const mockNavigate = (
      jest.requireMock('react-router-dom') as {
        __getMockNavigate: () => jest.Mock;
      }
    ).__getMockNavigate();

    renderWithQueryClient(
      <DataAssetsCoveragePieChartWidget
        chartFilter={{
          tier: ['Tier.Tier1'],
          serviceName: 'mysql',
          domainFqn: 'Finance',
        }}
      />
    );

    await act(async () => {
      await Promise.resolve();
    });

    const segmentNotCovered = await screen.findByTestId('segment-not-covered');
    await act(async () => {
      segmentNotCovered.click();
    });

    const { pathname, quickFilter } = parseExploreUrl(
      mockNavigate.mock.calls[0][0]
    );

    expect(pathname).toBe('/explore/tables');
    expect(quickFilter).toEqual({
      query: {
        bool: {
          must: [
            { bool: { should: [{ term: { 'entityType.keyword': 'table' } }] } },
            { bool: { should: [{ term: { 'tier.tagFQN': 'Tier.Tier1' } }] } },
            { term: { 'service.name.keyword': 'mysql' } },
            { term: { deleted: false } },
            {
              bool: {
                should: [
                  { term: { 'domains.fullyQualifiedName': 'Finance' } },
                  { prefix: { 'domains.fullyQualifiedName': 'Finance.' } },
                ],
              },
            },
          ],
          must_not: [{ exists: { field: 'testSuite.id' } }],
        },
      },
    });
  });

  it('should treat tables whose tests were all deleted as not covered', async () => {
    const navigate = jest.fn();
    (fetchEmptyTableTestSuiteIds as jest.Mock).mockResolvedValueOnce([
      'empty-suite-id',
    ]);
    (fetchEntityCoveredWithDQ as jest.Mock).mockResolvedValueOnce({
      data: [{ originEntityFQN: '1' }],
    });
    (fetchTotalEntityCount as jest.Mock).mockResolvedValueOnce({
      data: [{ fullyQualifiedName: '5' }],
    });
    (fetchTableCountWithTestSuite as jest.Mock).mockResolvedValueOnce({
      data: [{ fullyQualifiedName: '3' }],
    });
    // One of the three tables with a suite has no test left in it.
    (fetchTableCountInTestSuites as jest.Mock).mockResolvedValueOnce({
      data: [{ fullyQualifiedName: '1' }],
    });

    renderWithQueryClient(
      <DataAssetsCoveragePieChartWidget navigate={navigate} />
    );

    const segmentNotCovered = await screen.findByTestId('segment-not-covered');
    await act(async () => {
      segmentNotCovered.click();
    });

    expect(fetchTableCountInTestSuites).toHaveBeenCalledWith(undefined, [
      'empty-suite-id',
    ]);
    expect(CustomPieChart).toHaveBeenLastCalledWith(
      expect.objectContaining({
        data: [
          expect.objectContaining({ value: 1 }),
          expect.objectContaining({ value: 1 }),
          expect.objectContaining({ value: 3 }),
        ],
      }),
      expect.anything()
    );
    expect(
      parseExploreUrl(navigate.mock.calls[0][0]).quickFilter.query.bool.must_not
    ).toEqual([
      {
        bool: {
          must: [{ exists: { field: 'testSuite.id' } }],
          must_not: [{ terms: { 'testSuite.id.keyword': ['empty-suite-id'] } }],
        },
      },
    ]);
  });

  it('should still show the counts when the test suite lookups fail', async () => {
    (fetchEmptyTableTestSuiteIds as jest.Mock).mockRejectedValueOnce(
      new Error('search unavailable')
    );
    (fetchStaleTableTestSuiteIds as jest.Mock).mockRejectedValueOnce(
      new Error('search unavailable')
    );
    (fetchEntityCoveredWithDQ as jest.Mock).mockResolvedValueOnce({
      data: [{ originEntityFQN: '3' }],
    });
    (fetchTotalEntityCount as jest.Mock).mockResolvedValueOnce({
      data: [{ fullyQualifiedName: '8' }],
    });
    (fetchTableCountWithTestSuite as jest.Mock).mockResolvedValueOnce({
      data: [{ fullyQualifiedName: '5' }],
    });

    renderWithQueryClient(<DataAssetsCoveragePieChartWidget />);

    await screen.findByText('CustomPieChart.component');

    expect(showErrorToast).toHaveBeenCalledTimes(2);
    expect(CustomPieChart).toHaveBeenLastCalledWith(
      expect.objectContaining({
        data: [
          expect.objectContaining({ value: 3 }),
          expect.objectContaining({ value: 2 }),
          expect.objectContaining({ value: 3 }),
        ],
      }),
      expect.anything()
    );
  });

  it.each([
    ['the empty suite lookup', fetchEmptyTableTestSuiteIds],
    ['the empty suite count', fetchTableCountInTestSuites],
  ])('should list nothing in Explore when %s fails', async (_, request) => {
    const navigate = jest.fn();
    (fetchEmptyTableTestSuiteIds as jest.Mock).mockResolvedValueOnce([
      'empty-suite-id',
    ]);
    (request as jest.Mock).mockReset();
    (request as jest.Mock).mockRejectedValueOnce(new Error('unavailable'));
    (fetchEntityCoveredWithDQ as jest.Mock).mockResolvedValueOnce({
      data: [{ originEntityFQN: '3' }],
    });
    (fetchTotalEntityCount as jest.Mock).mockResolvedValueOnce({
      data: [{ fullyQualifiedName: '8' }],
    });
    (fetchTableCountWithTestSuite as jest.Mock).mockResolvedValueOnce({
      data: [{ fullyQualifiedName: '3' }],
    });

    renderWithQueryClient(
      <DataAssetsCoveragePieChartWidget navigate={navigate} />
    );

    for (const segment of ['segment-covered', 'segment-not-covered']) {
      const button = await screen.findByTestId(segment);
      await act(async () => {
        button.click();
      });
    }

    expect(showErrorToast).toHaveBeenCalled();
    expect(navigate.mock.calls).toEqual([
      ['/data-quality/test-suites'],
      ['/data-quality/test-suites'],
    ]);

    // mockReset dropped the default answers the other tests rely on.
    (fetchEmptyTableTestSuiteIds as jest.Mock).mockResolvedValue([]);
    (fetchTableCountInTestSuites as jest.Mock).mockResolvedValue({ data: [] });
  });

  it('should count every empty suite and open Test Suites when too many to link', async () => {
    const navigate = jest.fn();
    const emptyIds = Array.from({ length: 101 }, (_, i) => `empty-${i}`);
    (fetchEmptyTableTestSuiteIds as jest.Mock).mockResolvedValueOnce(emptyIds);
    (fetchEntityCoveredWithDQ as jest.Mock).mockResolvedValueOnce({
      data: [{ originEntityFQN: '1' }],
    });
    (fetchTotalEntityCount as jest.Mock).mockResolvedValueOnce({
      data: [{ fullyQualifiedName: '200' }],
    });

    renderWithQueryClient(
      <DataAssetsCoveragePieChartWidget navigate={navigate} />
    );

    const segmentNotCovered = await screen.findByTestId('segment-not-covered');
    await act(async () => {
      segmentNotCovered.click();
    });

    expect(fetchTableCountInTestSuites).toHaveBeenCalledWith(
      undefined,
      emptyIds
    );
    expect(navigate).toHaveBeenCalledWith('/data-quality/test-suites');
  });

  it('should list the covered tables as those with tests minus the not run ones', async () => {
    const navigate = jest.fn();
    mockTwoNotRunTables('2');

    renderWithQueryClient(
      <DataAssetsCoveragePieChartWidget navigate={navigate} />
    );

    const segmentCovered = await screen.findByTestId('segment-covered');
    await act(async () => {
      segmentCovered.click();
    });

    const { pathname, quickFilter } = parseExploreUrl(
      navigate.mock.calls[0][0]
    );

    expect(pathname).toBe('/explore/tables');
    expect(quickFilter.query.bool.must).toContainEqual({
      exists: { field: 'testSuite.id' },
    });
    expect(quickFilter.query.bool.must_not).toEqual([
      { terms: { 'testSuite.id.keyword': ['stale-1', 'stale-2'] } },
    ]);
  });

  it('should open Test Suites on Covered click when the list would not match', async () => {
    const navigate = jest.fn();
    mockTwoNotRunTables('1');

    renderWithQueryClient(
      <DataAssetsCoveragePieChartWidget navigate={navigate} />
    );

    const segmentCovered = await screen.findByTestId('segment-covered');
    await act(async () => {
      segmentCovered.click();
    });

    expect(navigate).toHaveBeenCalledWith('/data-quality/test-suites');
  });

  it('should use the supplied navigate function and test suites path', async () => {
    const navigate = jest.fn();

    renderWithQueryClient(
      <DataAssetsCoveragePieChartWidget
        navigate={navigate}
        redirectPath="/observability/data-quality/test-suites"
      />
    );

    await act(async () => {
      await Promise.resolve();
    });

    const coveredSegment = await screen.findByTestId('segment-covered');
    await act(async () => {
      coveredSegment.click();
    });

    expect(navigate).toHaveBeenCalledWith(
      '/observability/data-quality/test-suites'
    );

    navigate.mockClear();

    const notCoveredSegment = await screen.findByTestId('segment-not-covered');
    await act(async () => {
      notCoveredSegment.click();
    });

    expect(parseExploreUrl(navigate.mock.calls[0][0]).pathname).toBe(
      '/explore/tables'
    );
  });

  it('should keep the latest chartFilter data when a stale request resolves last', async () => {
    const release: Record<number, () => void> = {};
    const gates: Record<number, Promise<void>> = {
      1: new Promise((resolve) => {
        release[1] = resolve;
      }),
      100: new Promise((resolve) => {
        release[100] = resolve;
      }),
    };
    (fetchEntityCoveredWithDQ as jest.Mock).mockImplementation(
      async (filters: { startTs: number }) => {
        await gates[filters.startTs];

        return { data: [{ originEntityFQN: String(filters.startTs) }] };
      }
    );
    (fetchTotalEntityCount as jest.Mock).mockImplementation(
      async (filters: { startTs: number }) => {
        await gates[filters.startTs];

        return { data: [{ fullyQualifiedName: '1000' }] };
      }
    );
    (fetchTableCountWithTestSuite as jest.Mock).mockResolvedValue({
      data: [{ fullyQualifiedName: '300' }],
    });

    const { rerender } = renderWithQueryClient(
      <DataAssetsCoveragePieChartWidget
        chartFilter={{ startTs: 1, endTs: 10 }}
      />
    );
    rerender(
      <DataAssetsCoveragePieChartWidget
        chartFilter={{ startTs: 100, endTs: 200 }}
      />
    );

    await act(async () => release[100]());
    await screen.findByText('CustomPieChart.component');
    await act(async () => release[1]());
    act(() => {
      jest.runOnlyPendingTimers();
    });

    expect(CustomPieChart).toHaveBeenLastCalledWith(
      expect.objectContaining({
        data: [
          expect.objectContaining({ value: 100 }),
          expect.objectContaining({ value: 200 }),
          expect.objectContaining({ value: 700 }),
        ],
      }),
      expect.anything()
    );
  });

  it('should use the exact table count from fetchTotalEntityCount as the coverage denominator', async () => {
    (fetchEntityCoveredWithDQ as jest.Mock).mockResolvedValue({
      data: [{ originEntityFQN: '404' }],
    });
    (fetchTotalEntityCount as jest.Mock).mockResolvedValue({
      data: [{ fullyQualifiedName: '10233' }],
    });
    (fetchTableCountWithTestSuite as jest.Mock).mockResolvedValue({
      data: [{ fullyQualifiedName: '500' }],
    });

    renderWithQueryClient(<DataAssetsCoveragePieChartWidget />);

    await screen.findByText('CustomPieChart.component');

    expect(CustomPieChart).toHaveBeenLastCalledWith(
      expect.objectContaining({
        data: [
          expect.objectContaining({ value: 404 }),
          expect.objectContaining({ value: 96 }),
          expect.objectContaining({ value: 9733 }),
        ],
      }),
      expect.anything()
    );
  });
});
